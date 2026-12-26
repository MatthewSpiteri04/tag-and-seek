import base64,io,unittest
from unittest.mock import patch
from fastapi.testclient import TestClient
from PIL import Image
import main

img=Image.new('RGB',(128,128),(34,125,155));buf=io.BytesIO();img.save(buf,'JPEG');PHOTO=base64.b64encode(buf.getvalue()).decode('ascii')
CENTER=(40.72,-74.0)

class GameTests(unittest.TestCase):
    def setUp(self):
        main.ROOMS.clear();self.client=TestClient(main.app);self.time=1_800_000_000_000
        self.clock=patch('main.now',lambda:self.time);self.clock.start();self.addCleanup(self.clock.stop)
    def payload(self,mode='tag',active=2,seekers=2,rule='eliminate',manual=True):
        n=active+seekers;teams=[dict(name=f'Team {i+1}',destination=f'Finish {i+1}',lat=40.74+i*.001,lon=-73.99) if mode=='tag' else {'name':f'Team {i+1}'} for i in range(n)]
        body=dict(mode=mode,teams=teams,active_count=active,seeker_count=seekers,head_start_seconds=15,hide_action=rule)
        if manual:body['initial_active']=list(range(active))
        if mode=='hide':body['zone']=dict(lat=CENTER[0],lon=CENTER[1],start_radius_m=1000,end_radius_m=100,duration_seconds=120)
        return body
    def setup_room(self,mode='tag',active=2,seekers=2,rule='eliminate',manual=True):
        self.n=active+seekers;self.config=self.payload(mode,active,seekers,rule,manual);r=self.client.post('/rooms',json=self.config);self.assertEqual(r.status_code,200,r.text);j=r.json();self.code=j['state']['code'];self.tokens=[j['token']]
        for i in range(1,self.n):
            r=self.client.post(self.path('/join'),json={'team':i});self.assertEqual(r.status_code,200,r.text);self.tokens.append(r.json()['token'])
    def path(self,suffix):return '/rooms/'+self.code+suffix
    def headers(self,i):return {'Authorization':'Bearer '+self.tokens[i]}
    def state(self,i):return self.client.get(self.path('/state'),headers=self.headers(i)).json()
    def send(self,i,lat=CENTER[0],lon=CENTER[1],epoch=None):
        if epoch is None:epoch=self.state(i)['role_epoch']
        return self.client.post(self.path('/location'),headers=self.headers(i),json={'lat':lat,'lon':lon,'accuracy':7,'captured_at':self.time,'role_epoch':epoch})
    def start(self):
        for i in range(self.n):self.assertEqual(self.send(i,epoch=0).status_code,200)
        r=self.client.post(self.path('/start'),headers=self.headers(0));self.assertEqual(r.status_code,200,r.text);return r.json()
    def live(self):
        self.time+=16000
        for i in range(self.n):self.send(i)
    def submit(self,seeker,target,photo=PHOTO,epochs=None):
        s=self.state(seeker);a,b=epochs if epochs else (s['role_epoch'],s['teams'][target]['role_epoch']);return self.client.post(self.path('/catch'),headers=self.headers(seeker),json={'target':target,'seeker_epoch':a,'target_epoch':b,'photo':photo,'captured_at':self.time})
    def decision(self,i,id,accept=True):return self.client.post(self.path('/catch/decision'),headers=self.headers(i),json={'id':id,'accept':accept})
    def confirmed(self,seeker,target):
        r=self.submit(seeker,target);self.assertEqual(r.status_code,200,r.text);id=r.json()['pending_catch']['id'];r=self.decision(target,id);self.assertEqual(r.status_code,200,r.text);return r.json()
    def roles(self,s,role):return [t['index'] for t in s['teams'] if t['role']==role]
    def points(self,s,i):return s['teams'][i]['points']
    def test_counts_manual_random_and_auth(self):
        self.setup_room('tag',active=2,seekers=3);self.assertEqual(self.client.get(self.path('/state')).status_code,401);self.assertEqual(self.client.post(self.path('/join'),json={'team':6}).status_code,404);self.assertEqual(self.client.post(self.path('/join'),json={'team':1}).status_code,409);self.assertEqual(self.client.post(self.path('/start'),headers=self.headers(1)).status_code,403);self.assertEqual(self.client.post(self.path('/start'),headers=self.headers(0)).status_code,409)
        slots=self.client.get(self.path('/slots')).json();self.assertEqual(slots['active_count'],2);self.assertEqual(slots['seeker_count'],3);self.assertEqual(slots['teams'][0]['initial_role'],'runner');self.assertEqual(slots['teams'][3]['initial_role'],'seeker');self.assertEqual(self.roles(self.start(),'runner'),[0,1]);self.assertEqual(len(self.state(0)['teams']),5)
        self.setup_room('hide',active=5,seekers=1,manual=False);s=self.start();self.assertEqual(len(self.roles(s,'hider')),5);self.assertEqual(len(self.roles(s,'seeker')),1)
    def test_two_and_32_slots(self):
        self.setup_room('hide',active=1,seekers=1);self.assertEqual(len(self.start()['teams']),2)
        self.setup_room('hide',active=31,seekers=1);s=self.start();self.assertEqual(len(self.roles(s,'hider')),31);self.assertEqual(len(s['teams']),32)
    def test_invalid_counts_roles_config(self):
        body=self.payload('hide');body['active_count']=3;self.assertEqual(self.client.post('/rooms',json=body).status_code,400)
        body=self.payload('hide');body['initial_active']=[0,0];self.assertEqual(self.client.post('/rooms',json=body).status_code,400)
        body=self.payload('hide');body['zone']['end_radius_m']=2000;self.assertEqual(self.client.post('/rooms',json=body).status_code,400)
        body=self.payload('hide',32,1);self.assertEqual(self.client.post('/rooms',json=body).status_code,422)
        body=self.payload('hide');body['hide_action']='unknown';self.assertEqual(self.client.post('/rooms',json=body).status_code,422)
    def test_tag_multiple_runners_independent_head_starts(self):
        self.setup_room();self.start();self.assertEqual(self.state(2)['runner_positions'],[]);self.assertEqual(self.submit(2,0).status_code,409);self.live()
        self.assertEqual({p['index'] for p in self.state(2)['runner_positions']},{0,1});self.assertEqual(self.state(0)['runner_positions'],[])
        res=self.submit(2,0);self.assertEqual(res.status_code,200,res.text);id1=res.json()['pending_catch']['id'];self.assertNotIn('photo',res.json()['pending_catch']);self.assertTrue(self.state(0)['pending_catch']['photo']);self.assertIsNone(self.state(3)['pending_catch']);self.assertEqual(self.decision(1,id1).status_code,403);self.assertEqual(self.submit(3,0).status_code,409)
        res=self.submit(3,1);self.assertEqual(res.status_code,200,res.text);id2=res.json()['pending_catch']['id'];self.assertEqual(self.state(3)['pending_count'],2)
        r=self.decision(0,id1);self.assertEqual(r.status_code,200,r.text);s=r.json();self.assertEqual(self.roles(s,'runner'),[1,2]);self.assertEqual(s['phase'],'playing');self.assertEqual(self.points(s,2),1);self.assertEqual({p['index'] for p in s['runner_positions']},{1});self.assertEqual(s['pending_count'],1)
        # Unrelated role changes do not void a different pending claim.
        r=self.decision(1,id2);self.assertEqual(r.status_code,200,r.text);s=r.json();self.assertEqual(self.roles(s,'runner'),[2,3]);self.assertEqual(self.points(s,2),1);self.assertEqual(self.points(s,3),1);self.assertEqual(s['runner_positions'],[])
        self.assertEqual(self.decision(1,id2).status_code,409);self.assertEqual(self.submit(0,2).status_code,409);self.live();self.assertEqual({p['index'] for p in self.state(0)['runner_positions']},{2,3})
    def test_tag_photo_validation_proximity_and_reject(self):
        self.setup_room();self.start();self.live();self.time+=1000;self.send(2,lat=41,lon=-74);self.assertEqual(self.submit(2,0).status_code,409);self.time+=1000;self.send(2);self.assertEqual(self.submit(2,0,photo='not-a-valid-image-aa').status_code,400);self.assertEqual(self.submit(2,0,epochs=(999,1)).status_code,409)
        p=self.submit(2,0).json()['pending_catch'];self.assertEqual(self.decision(0,p['id'],False).status_code,200);self.assertEqual(self.points(self.state(2),2),0)
        p=self.submit(2,0).json()['pending_catch'];self.time+=main.PHOTO_TIMEOUT_MS+1;self.assertIsNone(self.state(0)['pending_catch']);self.assertEqual(self.decision(0,p['id']).status_code,409);self.assertEqual(self.points(self.state(2),2),0)
    def test_tag_winning_and_stale_epoch(self):
        self.setup_room();self.start();self.live();d=self.state(3)['destination'];self.time+=1000;self.send(3,d['lat'],d['lon']);self.assertEqual(self.state(3)['winning_teams'],[])
        self.confirmed(2,0);d=self.state(2)['destination'];self.time+=1000;self.send(2,d['lat'],d['lon'],epoch=1);self.assertEqual(self.state(2)['winning_teams'],[]);self.send(2,d['lat'],d['lon']);self.assertEqual(self.state(2)['winning_teams'],[2]);self.assertEqual(self.points(self.state(0),2),1)
    def test_hide_eliminate_points_and_win_all_found(self):
        self.setup_room('hide',3,2,'eliminate');self.start();self.live();self.confirmed(3,0);s=self.state(0);self.assertEqual(s['role'],'eliminated');self.assertEqual(self.points(s,3),1);self.assertEqual(s['phase'],'playing');self.assertIsNone(s['own_position']);self.assertEqual(self.submit(0,1).status_code,409)
        self.confirmed(4,1);self.confirmed(3,2);s=self.state(3);self.assertEqual(s['phase'],'finished');self.assertEqual(s['winning_teams'],[3,4]);self.assertEqual(self.points(s,3),2);self.assertEqual(self.points(s,4),1)
    def test_hide_convert_points_new_seeker_can_catch(self):
        self.setup_room('hide',3,2,'convert');self.start();self.live();self.confirmed(3,0);s=self.state(0);self.assertEqual(s['role'],'seeker');self.assertEqual(self.points(s,3),1);self.assertEqual(s['phase'],'playing');self.confirmed(3,1);self.time+=1000;self.send(0);self.confirmed(0,2);s=self.state(0);self.assertEqual(s['winning_teams'],[0,1,2,3,4]);self.assertEqual(self.points(s,3),2);self.assertEqual(self.points(s,0),1);self.assertEqual(self.points(s,1),0)
    def test_hide_shrink_multiple_hiders_private(self):
        self.setup_room('hide',3,2);self.start();self.assertEqual(self.state(0)['zone']['radius_m'],1000);self.live();self.time+=59000
        for i in range(self.n):self.send(i);s=self.state(i);self.assertEqual(s['runner_positions'],[]);self.assertIsNone(s['destination']);self.assertAlmostEqual(s['zone']['radius_m'],550,delta=8)
    def test_hide_outside_eliminates_only_that_hider(self):
        self.setup_room('hide',2,2,'convert');self.start();self.live();self.time+=1000;self.send(0,lat=40.75,lon=-74);self.assertEqual(self.state(0)['outside_seconds_remaining'],30);self.assertIsNone(self.state(1)['outside_seconds_remaining']);self.time+=31000;self.send(0,lat=40.75,lon=-74);s=self.state(1);self.assertEqual(s['phase'],'playing');self.assertEqual(self.roles(s,'hider'),[1]);self.assertEqual(self.roles(s,'eliminated'),[0]);self.assertEqual(self.points(s,2),0)
    def test_hide_surviving_hiders_win_and_points_retained(self):
        self.setup_room('hide',3,2);self.start();self.live();self.confirmed(3,0);self.time+=119000
        # Submit a fresh deadline fix directly without changing the eliminated hider.
        for i in (1,2):self.send(i)
        s=self.state(1);self.assertEqual(s['phase'],'finished');self.assertEqual(s['winning_teams'],[1,2]);self.assertEqual(self.points(s,3),1)
    def test_hide_stale_deadline_and_leave(self):
        self.setup_room('hide',2,1);self.start();self.live();self.time+=119000+main.FRESH_MS+1;s=self.state(0);self.assertEqual(s['phase'],'finished');self.assertEqual(s['winning_teams'],[2]);self.assertEqual(self.points(s,2),0)
        self.setup_room('hide',2,1);self.start();self.live();self.confirmed(2,0);self.client.post(self.path('/leave'),headers=self.headers(0));self.assertEqual(self.state(1)['phase'],'playing');self.client.post(self.path('/leave'),headers=self.headers(2));self.assertEqual(self.state(1)['phase'],'cancelled');self.time+=main.TTL_MS+1;self.assertEqual(self.client.get(self.path('/state'),headers=self.headers(1)).status_code,404)

if __name__=='__main__':unittest.main(verbosity=2)
