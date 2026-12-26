from pathlib import Path
from reportlab.pdfbase import pdfmetrics
from reportlab.pdfbase.ttfonts import TTFont

for font in ("DejaVuSans", "DejaVuSans-Bold"):
    pdfmetrics.registerFont(
        TTFont(font, str(Path(__file__).parent / "fonts" / (font + ".ttf")))
    )
import base64
from datetime import datetime, timezone
from io import BytesIO
from xml.sax.saxutils import escape
from threading import Lock
from reportlab.lib import colors
from reportlab.lib.pagesizes import A4
from reportlab.lib.styles import ParagraphStyle
from reportlab.platypus import SimpleDocTemplate, Image, Paragraph, KeepTogether, Spacer

gate = Lock()


def stamp(t):
    return (
        datetime.fromtimestamp(t / 1000, timezone.utc).strftime("%d %b %Y %H:%M:%S UTC")
        if t
        else "—"
    )


def render(r, teams):
    with gate:
        out = BytesIO()
        doc = SimpleDocTemplate(
            out,
            pagesize=A4,
            leftMargin=40,
            rightMargin=40,
            topMargin=55,
            bottomMargin=50,
            title="Tag & Seek | " + r["code"],
        )

        def page(c, d):
            c.saveState()
            c.setFillColorRGB(0.19, 0.09, 0.32)
            c.setFont("DejaVuSans-Bold", 10)
            c.drawString(
                40, 810, "TAG & SEEK     /     " + r["code"] + "     /     GAME RECORD"
            )
            c.drawRightString(554, 810, "PAGE  " + str(d.page))
            c.setStrokeColorRGB(0.85, 0.13, 0.48)
            c.line(40, 800, 554, 800)
            c.setFont("DejaVuSans", 9)
            c.drawString(
                40,
                27,
                "Verified by   _____________________________________                Date   __________________",
            )
            c.restoreState()

        def line(s, size=10, bold=False):
            return Paragraph(
                escape(str(s)).replace("\n", "<br/>"),
                ParagraphStyle(
                    "copy",
                    fontName="DejaVuSans-Bold" if bold else "DejaVuSans",
                    fontSize=size,
                    leading=size + 4,
                    spaceAfter=5,
                    textColor=colors.HexColor("#381959" if bold else "#232036"),
                ),
            )

        def name(i):
            return teams[i]["name"]

        story = [
            line(
                ("Tag" if r["mode"] == "tag" else "Hide & Seek")
                + "  /  "
                + r["phase"].upper(),
                22,
                True,
            ),
            line(stamp(r["started_at"]) + "  to  " + stamp(r["stopped_at"])),
            line(
                "Winners   " + (", ".join(map(name, r["winning_teams"])) or "None"),
                14,
                True,
            ),
            line(
                "Challenge approval   "
                + ("Host" if r["host_approval"] else "Automatic")
            ),
            Spacer(1, 8),
        ]
        for t in teams:
            story.extend(
                [
                    line(
                        f"{t['name']}   /   {t['points']} pts   /   {t['catches']} catches   /   {t['tokens']} tokens",
                        12,
                        True,
                    ),
                    line(t["players"]),
                ]
            )
        story.append(line(f"Evidence   /   {len(r['updates'])} submissions", 17, True))
        for index, u in enumerate(r["updates"], 1):
            title = (
                "Catch   /   " + name(u["team"]) + " to " + name(u["target"])
                if u["kind"] == "catch"
                else "Challenge   /   " + name(u["team"]) + "   /   " + u["name"]
            )
            group = [
                Spacer(1, 10),
                line(f"{index:03}    {title}", 13, True),
                line(
                    f"{u['status'].upper()}    |    {u['player']}    |    {stamp(u['time'])}",
                    10,
                    True,
                ),
            ]
            if u["kind"] == "challenge":
                group.extend(
                    [
                        line(u["description"]),
                        line("Answer / notes   " + (u["note"] or "—")),
                        line(
                            "Tokens awarded   "
                            + str(u["reward"] if u["status"] == "approved" else 0)
                        ),
                    ]
                )
            else:
                group.append(line("Photographed   " + stamp(u["captured_at"])))
            group.append(
                line(
                    "Decision   "
                    + stamp(u.get("decided_at"))
                    + "   "
                    + (u.get("reviewer") or "")
                )
            )
            if u["image"]:
                image = Image(BytesIO(base64.b64decode(r["images"][u["id"]])))
                image._restrictSize(420, 215)
                image.hAlign = "LEFT"
                group.append(image)
            group.append(
                line(
                    "[   ] Valid      [   ] Disputed      Notes   _____________________________________________"
                )
            )
            story.append(KeepTogether(group))
        doc.build(story, onFirstPage=page, onLaterPages=page)
        return out.getvalue()
