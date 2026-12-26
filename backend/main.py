"""Tag & Seek v3: configurable teams, rotating runners, multi-hider rules and photo catches."""
from __future__ import annotations

import asyncio
import base64
import binascii
import io
import math
import secrets
import time
from contextlib import asynccontextmanager, suppress
from threading import RLock
from typing import Annotated, Literal

from PIL import Image, UnidentifiedImageError
from fastapi import FastAPI, Header, HTTPException
from pydantic import BaseModel, Field

LOCK = RLock()
ROOMS: dict[str, dict] = {}
MAX_TEAMS = 32
TTL_MS = 12 * 60 * 60 * 1000
FRESH_MS = 45_000
MAX_ACCURACY = 100.0
CATCH_RADIUS = 150.0
WIN_RADIUS = 100.0
PHOTO_MAX_BYTES = 225_000
PHOTO_TIMEOUT_MS = 90_000
PHOTO_BUDGET = 12_000_000
OUTSIDE_GRACE_MS = 30_000


def now() -> int: return int(time.time() * 1000)


def prune_expired(current):
    for key in list(ROOMS):
        if current - ROOMS[key]['created_at'] > TTL_MS: del ROOMS[key]


@asynccontextmanager
async def lifespan(_app):
    async def sweep():
        while True:
            await asyncio.sleep(10)
            with LOCK:
                current=now();prune_expired(current)
                for r in ROOMS.values(): advance(r,current)
    task=asyncio.create_task(sweep())
    try: yield
    finally:
        task.cancel()
        with suppress(asyncio.CancelledError): await task


app=FastAPI(title='Tag & Seek',version='3.0.0',lifespan=lifespan)


def random_code(n=8): return ''.join(secrets.choice('ABCDEFGHJKLMNPQRSTUVWXYZ23456789') for _ in range(n))


def distance(lat1,lon1,lat2,lon2):
    a,b=math.radians(lat1),math.radians(lat2)
    x=math.sin((b-a)/2)**2+math.cos(a)*math.cos(b)*math.sin(math.radians(lon2-lon1)/2)**2
    return 6371000*2*math.asin(min(1,math.sqrt(x)))


class TeamConfig(BaseModel):
    name: str=Field(min_length=1,max_length=24)
    destination: str|None=Field(default=None,max_length=80)
    lat: float|None=Field(default=None,ge=-85,le=85,allow_inf_nan=False)
    lon: float|None=Field(default=None,ge=-180,le=180,allow_inf_nan=False)


class ZoneConfig(BaseModel):
    lat: float=Field(ge=-85,le=85,allow_inf_nan=False)
    lon: float=Field(ge=-180,le=180,allow_inf_nan=False)
    start_radius_m: int=Field(default=1500,ge=100,le=50000)
    end_radius_m: int=Field(default=150,ge=50,le=50000)
    duration_seconds: int=Field(default=2700,ge=60,le=21600)


class CreateRoom(BaseModel):
    mode: Literal['tag','hide']
    teams: list[TeamConfig]=Field(min_length=2,max_length=MAX_TEAMS)
    active_count: int=Field(ge=1,le=MAX_TEAMS-1)
    seeker_count: int=Field(ge=1,le=MAX_TEAMS-1)
    initial_active: list[int]|None=Field(default=None,max_length=MAX_TEAMS)
    hide_action: Literal['eliminate','convert']='eliminate'
    head_start_seconds: int=Field(default=300,ge=15,le=1800)
    zone: ZoneConfig|None=None


class JoinRoom(BaseModel): team: int=Field(ge=0,le=MAX_TEAMS-1)


class Position(BaseModel):
    lat: float=Field(ge=-90,le=90,allow_inf_nan=False)
    lon: float=Field(ge=-180,le=180,allow_inf_nan=False)
    accuracy: float=Field(gt=0,le=10000,allow_inf_nan=False)
    captured_at: int=Field(ge=0)
    role_epoch: int=Field(ge=0)


class PhotoCatch(BaseModel):
    target: int=Field(ge=0,le=MAX_TEAMS-1)
    seeker_epoch: int=Field(ge=1)
    target_epoch: int=Field(ge=1)
    photo: str=Field(min_length=16,max_length=300_000)
    captured_at: int=Field(ge=0)


class CatchDecision(BaseModel):
    id: str=Field(min_length=8,max_length=40)
    accept: bool


@app.middleware('http')
async def no_cache(request,call_next):
    try:
        if int(request.headers.get('content-length','0'))>350_000:
            from fastapi.responses import JSONResponse
            return JSONResponse({'detail':'Request too large'},status_code=413,headers={'Cache-Control':'no-store'})
    except ValueError: pass
    response=await call_next(request);response.headers['Cache-Control']='no-store';return response


def room_for(code):
    prune_expired(now());r=ROOMS.get(code.upper())
    if r is None: raise HTTPException(404,'Lobby not found or expired.')
    return r


def authenticate(r,authorization):
    if not authorization or not authorization.startswith('Bearer '): raise HTTPException(401,'Missing team session.')
    token=authorization[7:]
    for i,t in enumerate(r['teams']):
        if t['token'] and secrets.compare_digest(t['token'],token): return i
    raise HTTPException(401,'Invalid team session.')


def fresh(t,current):
    p=t['position']
    return bool(p and p['role_epoch']==t['epoch'] and 0<=current-p['updated_at']<=FRESH_MS and -15000<=current-p['captured_at']<=FRESH_MS and p['accuracy']<=MAX_ACCURACY)


def public_position(p): return {k:p[k] for k in ('lat','lon','accuracy','updated_at')}


def event(r,text): r['event']={'id':secrets.token_hex(8),'text':text,'time':now()}


def active_role(r): return 'runner' if r['mode']=='tag' else 'hider'


def indices(r,role): return [i for i,t in enumerate(r['teams']) if t['role']==role]


def pending_for(r,index):
    return next((p for p in r['pending'].values() if index in (p['submitted_by'],p['target'])),None)


def set_role(r,index,role,protected_until=0):
    t=r['teams'][index];t['role']=role;t['epoch']+=1;t['position']=None;t['protected_until']=protected_until;t['outside_since']=None


def finish(r,winners,text):
    r['phase']='finished';r['winning_teams']=sorted(set(winners));r['pending'].clear()
    for t in r['teams']: t['position']=None
    event(r,text)


def start_game(r):
    r['phase']='playing';r['round']=1;r['head_start_until']=now()+r['head_start_seconds']*1000
    actives=set(r['initial_active'] if r['initial_active'] is not None else secrets.SystemRandom().sample(range(len(r['teams'])),r['active_count']))
    for i in range(len(r['teams'])): set_role(r,i,active_role(r) if i in actives else 'seeker',r['head_start_until'] if i in actives else 0)
    event(r,f"Game started: {len(actives)} {active_role(r)}(s), {len(r['teams'])-len(actives)} seeker(s). Head start begun.")


def zone_view(r,current):
    z=r['zone']
    if not z:return None
    if r['phase']=='lobby': remaining=z['duration_seconds'];elapsed=0
    else: elapsed=max(0,(current-r['head_start_until'])/1000);remaining=max(0,math.ceil(z['duration_seconds']-elapsed))
    fraction=min(1,elapsed/z['duration_seconds']);radius=z['start_radius_m']+(z['end_radius_m']-z['start_radius_m'])*fraction
    return dict(z,radius_m=round(radius,2),remaining_seconds=remaining,ends_at=r['head_start_until']+z['duration_seconds']*1000 if r['phase']!='lobby' else 0)


def resolve_hider(r,index,reason,caught=False):
    """Convert only confirmed catches; zone/time violations always eliminate."""
    new='seeker' if caught and r['hide_action']=='convert' else 'eliminated'
    set_role(r,index,new);r['round']+=1
    event(r,f"{r['teams'][index]['name']} {reason}; {'now a seeker' if new=='seeker' else 'eliminated'}.")


def finish_hide_if_done(r):
    if indices(r,'hider'):return
    survivors=indices(r,'survived')
    if survivors: finish(r,survivors,'Time is up. The surviving hider teams win!')
    else: finish(r,indices(r,'seeker'),'All hiders are found or out. The seekers win!')


def advance(r,current):
    if r['phase']!='playing':return
    for id,p in list(r['pending'].items()):
        if current>=p['expires_at']:
            del r['pending'][id];event(r,f"{r['teams'][p['submitted_by']]['name']}'s photo catch expired.")
    if r['mode']!='hide' or current<r['head_start_until']:return
    z=zone_view(r,current)
    for idx in indices(r,'hider'):
        t=r['teams'][idx];p=t['position'];good=fresh(t,current) and p['updated_at']>=r['head_start_until'];outside=False
        if good:
            outside=distance(p['lat'],p['lon'],z['lat'],z['lon'])>z['radius_m']+min(50,p['accuracy'])
            if outside:
                if t['outside_since'] is None:t['outside_since']=current
            else:t['outside_since']=None
        # A submitted photo claim gets its own review window; other hiders continue playing.
        if pending_for(r,idx):continue
        if good and outside and current-t['outside_since']>=OUTSIDE_GRACE_MS:
            resolve_hider(r,idx,'remained outside the zone');continue
        if current>=z['ends_at']:
            if good:
                if outside:resolve_hider(r,idx,'was outside the final zone')
                else:set_role(r,idx,'survived');r['round']+=1;event(r,f"{t['name']} survived the timer!")
            elif current>=z['ends_at']+FRESH_MS:resolve_hider(r,idx,'had no fresh GPS at the final deadline')
    finish_hide_if_done(r)


def view(r,me):
    current=now();advance(r,current);phase=r['phase'];own=r['teams'][me]
    if phase=='playing' and current<r['head_start_until']:phase='head_start'
    team_data=[]
    for i,t in enumerate(r['teams']):
        team_data.append(dict(index=i,name=t['name'],joined=bool(t['token']),gps_ready=fresh(t,current),role=t['role'],role_epoch=t['epoch'],protected_until=t['protected_until'],points=t['points'],pending=pending_for(r,i) is not None))
    destination={k:own[k] for k in ('destination','lat','lon')} if r['mode']=='tag' else None
    result=dict(code=r['code'],team=me,host=me==0,mode=r['mode'],phase=phase,round=r['round'],role=own['role'],role_epoch=own['epoch'],own_protected_until=own['protected_until'],winning_teams=r['winning_teams'],teams=team_data,active_count=r['active_count'],seeker_count=r['seeker_count'],hide_action=r['hide_action'],
                head_start_seconds=r['head_start_seconds'],head_start_until=r['head_start_until'],server_time=current,destination=destination,zone=zone_view(r,current),outside_seconds_remaining=None,own_position=public_position(own['position']) if own['position'] else None,runner_positions=[],pending_catch=None,pending_count=len(r['pending']),event=r['event'])
    # The server never returns other seekers' coordinates, or any hider's GPS in Hide & Seek.
    if r['mode']=='tag' and phase=='playing' and own['role']=='seeker':
        for i in indices(r,'runner'):
            t=r['teams'][i];p=t['position']
            if current>=t['protected_until'] and p and p['role_epoch']==t['epoch'] and p['updated_at']>=t['protected_until']:
                result['runner_positions'].append(dict(public_position(p),index=i,name=t['name']))
    if phase=='playing' and r['mode']=='hide' and own['role']=='hider' and own['outside_since'] is not None:
        result['outside_seconds_remaining']=max(0,math.ceil((OUTSIDE_GRACE_MS-(current-own['outside_since']))/1000))
    p=pending_for(r,me)
    if p and phase=='playing':
        pending={k:p[k] for k in ('id','submitted_by','target','expires_at')};pending['can_confirm']=me==p['target']
        if me==p['target']:pending['photo']=p['photo']
        result['pending_catch']=pending
    return result


def issue_token():return secrets.token_urlsafe(32)


def validate_photo(encoded):
    try:
        raw=base64.b64decode(encoded,validate=True)
        if len(raw)>PHOTO_MAX_BYTES:raise ValueError('Photo too large')
        with Image.open(io.BytesIO(raw)) as im:
            if im.format!='JPEG' or not (32<=im.width<=1600 and 32<=im.height<=1600):raise ValueError('Invalid photo size or type')
            im.load();im.thumbnail((1000,1000));out=io.BytesIO();im.convert('RGB').save(out,'JPEG',quality=78,optimize=True)
        content=out.getvalue()
        if len(content)>PHOTO_MAX_BYTES:raise ValueError('Compressed photo too large')
        return base64.b64encode(content).decode('ascii')
    except (ValueError,OSError,binascii.Error,UnidentifiedImageError,Image.DecompressionBombError):raise HTTPException(400,'Invalid JPEG catch photo. Take a new photo and retry.')


@app.get('/health')
def health():return {'ok':True,'game':'Tag & Seek','version':3}


@app.get('/')
def root():return {'name':'Tag & Seek','health':'/health'}


@app.post('/rooms')
def create(data:CreateRoom):
    with LOCK:
        prune_expired(now())
        if len(ROOMS)>=200:raise HTTPException(503,'Server full; try again later.')
        n=len(data.teams)
        if data.active_count+data.seeker_count!=n:raise HTTPException(400,'Runner/hider and seeker counts must match the team slots.')
        if data.initial_active is not None and (len(data.initial_active)!=data.active_count or len(set(data.initial_active))!=data.active_count or any(i<0 or i>=n for i in data.initial_active)):
            raise HTTPException(400,'Select exactly the configured number of initial runners/hiders.')
        if len({t.name.strip().casefold() for t in data.teams})!=n or any(not t.name.strip() for t in data.teams):raise HTTPException(400,'Use distinct non-empty team names.')
        if data.mode=='tag' and any(not t.destination or not t.destination.strip() or t.lat is None or t.lon is None for t in data.teams):raise HTTPException(400,'Choose a finish name and map location for each team.')
        if data.mode=='hide' and (not data.zone or data.zone.end_radius_m>=data.zone.start_radius_m):raise HTTPException(400,'Choose a zone whose final radius is smaller than its starting radius.')
        code=random_code()
        while code in ROOMS:code=random_code()
        teams=[dict(t.model_dump(),token=None,position=None,role='waiting',epoch=0,protected_until=0,outside_since=None,points=0) for t in data.teams]
        token=issue_token();teams[0]['token']=token
        r=dict(code=code,mode=data.mode,teams=teams,active_count=data.active_count,seeker_count=data.seeker_count,initial_active=data.initial_active,hide_action=data.hide_action,zone=data.zone.model_dump() if data.mode=='hide' else None,created_at=now(),phase='lobby',round=0,winning_teams=[],head_start_seconds=data.head_start_seconds,head_start_until=0,pending={},event=None)
        ROOMS[code]=r;event(r,'Lobby created.');return {'token':token,'state':view(r,0)}


@app.get('/rooms/{code}/slots')
def slots(code:str):
    with LOCK:
        r=room_for(code)
        if r['phase']!='lobby':raise HTTPException(409,'This game has already started or ended.')
        return {'mode':r['mode'],'active_count':r['active_count'],'seeker_count':r['seeker_count'],'teams':[dict(index=i,name=t['name'],joined=bool(t['token']),initial_role=(active_role(r) if i in r['initial_active'] else 'seeker') if r['initial_active'] is not None else None) for i,t in enumerate(r['teams'])]}


@app.post('/rooms/{code}/join')
def join(code:str,data:JoinRoom):
    with LOCK:
        r=room_for(code)
        if r['phase']!='lobby':raise HTTPException(409,'This game has already started or ended.')
        if data.team>=len(r['teams']):raise HTTPException(404,'Team slot does not exist.')
        t=r['teams'][data.team]
        if t['token']:raise HTTPException(409,'Team already occupied.')
        token=issue_token();t['token']=token;event(r,f"{t['name']} joined.");return {'token':token,'state':view(r,data.team)}


@app.get('/rooms/{code}/state')
def state(code:str,authorization:Annotated[str|None,Header()]=None):
    with LOCK:r=room_for(code);me=authenticate(r,authorization);return view(r,me)


@app.post('/rooms/{code}/start')
def start(code:str,authorization:Annotated[str|None,Header()]=None):
    with LOCK:
        r=room_for(code);me=authenticate(r,authorization)
        if me!=0:raise HTTPException(403,'Only the host can start.')
        if r['phase']!='lobby':raise HTTPException(409,'Game already started.')
        if not all(t['token'] and fresh(t,now()) for t in r['teams']):raise HTTPException(409,'All configured teams must join and have a fresh accurate GPS fix.')
        start_game(r);return view(r,me)


@app.post('/rooms/{code}/location')
def location(code:str,data:Position,authorization:Annotated[str|None,Header()]=None):
    with LOCK:
        r=room_for(code);me=authenticate(r,authorization);current=now();t=r['teams'][me]
        if r['phase'] in ('finished','cancelled') or t['role'] in ('eliminated','survived') or data.role_epoch!=t['epoch']:return view(r,me)
        if not current-60000<=data.captured_at<=current+15000:raise HTTPException(400,'GPS fix is stale or the phone clock is incorrect.')
        old=t['position']
        if old and data.captured_at<=old['captured_at']:return view(r,me)
        t['position']=dict(data.model_dump(),updated_at=current);advance(r,current)
        if r['mode']=='tag' and r['phase']=='playing' and t['role']=='runner' and not pending_for(r,me) and data.accuracy<=MAX_ACCURACY and distance(data.lat,data.lon,t['lat'],t['lon'])<=WIN_RADIUS:
            finish(r,[me],f"{t['name']} reached its destination and won!")
        return view(r,me)


@app.post('/rooms/{code}/catch')
def catch(code:str,data:PhotoCatch,authorization:Annotated[str|None,Header()]=None):
    with LOCK:
        r=room_for(code);me=authenticate(r,authorization);current=now();advance(r,current)
        if r['phase']!='playing' or current<r['head_start_until']:raise HTTPException(409,'Catches are disabled during the initial head start or when the game ends.')
        if me==data.target or data.target>=len(r['teams']):raise HTTPException(400,'Choose a valid target team.')
        seeker=r['teams'][me];target=r['teams'][data.target]
        if seeker['role']!='seeker' or target['role']!=active_role(r):raise HTTPException(409,'The selected teams are not an active seeker and target.')
        if seeker['epoch']!=data.seeker_epoch or target['epoch']!=data.target_epoch:raise HTTPException(409,'One of the selected teams changed roles; try again.')
        if current<target['protected_until']:raise HTTPException(409,'This runner is still in their head start.')
        if pending_for(r,me) or pending_for(r,data.target):raise HTTPException(409,'One of the selected teams already has a pending catch.')
        if not current-120000<=data.captured_at<=current+15000:raise HTTPException(400,'Take a new photo at the catch.')
        if not fresh(target,current) or not fresh(seeker,current):raise HTTPException(409,'Both selected teams need a fresh GPS fix to submit a catch.')
        a,b=target['position'],seeker['position']
        if a['updated_at']<target['protected_until'] or distance(a['lat'],a['lon'],b['lat'],b['lon'])>CATCH_RADIUS:raise HTTPException(409,'Teams are too far apart or GPS has not updated since the head start.')
        if r['mode']=='hide' and current>=zone_view(r,current)['ends_at']:raise HTTPException(409,'The hiding timer has ended.')
        if sum(len(p['photo']) for room in ROOMS.values() for p in room['pending'].values())+len(data.photo)>PHOTO_BUDGET:raise HTTPException(503,'Photo review capacity is busy. Try again shortly.')
        image=validate_photo(data.photo);id=secrets.token_hex(12)
        r['pending'][id]=dict(id=id,submitted_by=me,target=data.target,expires_at=current+PHOTO_TIMEOUT_MS,photo=image)
        event(r,f"{seeker['name']} submitted a catch for {target['name']}. Waiting for review.");return view(r,me)


@app.post('/rooms/{code}/catch/decision')
def decision(code:str,data:CatchDecision,authorization:Annotated[str|None,Header()]=None):
    with LOCK:
        r=room_for(code);me=authenticate(r,authorization);advance(r,now());p=r['pending'].get(data.id)
        if r['phase']!='playing' or not p:raise HTTPException(409,'This catch is no longer pending.')
        if me!=p['target']:raise HTTPException(403,'Only the photographed team can review this catch.')
        seeker=p['submitted_by'];old_name=r['teams'][me]['name'];new_name=r['teams'][seeker]['name'];del r['pending'][data.id]
        if not data.accept:event(r,f'{old_name} rejected the catch photo.');return view(r,me)
        # Exactly once per accepted photo; rejected/expired/zone violations give no points.
        r['teams'][seeker]['points']+=1
        if r['mode']=='tag':
            set_role(r,me,'seeker');set_role(r,seeker,'runner',now()+r['head_start_seconds']*1000);r['round']+=1
            event(r,f'{new_name} tagged {old_name} (+1 point) and is now a runner!')
        else:
            resolve_hider(r,me,f'was found by {new_name} (+1 point)',caught=True);finish_hide_if_done(r)
        return view(r,me)


@app.post('/rooms/{code}/leave')
def leave(code:str,authorization:Annotated[str|None,Header()]=None):
    with LOCK:
        r=room_for(code);me=authenticate(r,authorization);t=r['teams'][me]
        if r['phase']=='lobby' and me!=0:t['token']=None;t['position']=None;event(r,f"{t['name']} left.")
        elif r['phase']=='lobby' or (r['phase']=='playing' and t['role'] not in ('eliminated','survived')):
            r['phase']='cancelled';r['pending'].clear()
            for team in r['teams']:team['position']=None
            event(r,f"{t['name']} left. Game cancelled.")
        return {'ok':True}
