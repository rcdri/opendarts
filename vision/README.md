# How opendarts sees darts

A photo goes in, a score comes out, in six steps. From step 2 on everything happens in board millimetres, so the camera angle stops mattering.

1. **Find the board.** `BoardNet` looks at a 256 x 256 copy of the picture and marks the scoring area and the bull. The outline of a circle plus the image of its centre pin down the camera position, except for how the board is turned. The black and white pattern narrows that to ten options. If the next step cannot settle, the picture is flattened with this rough answer and searched again, which makes views beyond 70 degrees work far more often.
2. **Line it up exactly.** No network here, just geometry (`align.py`). Every wire's place on a real board is known, so about 800 short search lines look for the spokes and ring edges near where they should be, and one camera position is fitted to all of them. Wires hidden by darts, glare or damage are voted down. This runs again on every look, so a knocked phone corrects itself.
3. **Work out which way up it is.** Three clues are weighed against each other: the printed numbers, as far as `NumberNet` can read them, the fact that boards hang with the 20 at the top, and the fact that the 20 is black. Worn, painted over or missing numbers add nothing, and the other clues take over. Clear numbers win, even when someone turned the number ring so that the 20 sits on a white wedge. Once a person has confirmed the rotation, it is remembered.
4. **Flatten it.** The board is redrawn as if seen from straight ahead, 480 x 480 pixels.
5. **Find the darts.** `TipNet` marks where points enter the board, to a fraction of a pixel. It also marks every dart body, and each piece of body points at its own tip. Bodies confirm tips, and when a tip is hidden behind another dart, the part of its body that can be seen still says where it is.

6. **Look again.** A dartboard looks the same in a mirror and turned by two numbers, so the same photo can be looked at in eight ways. The eight answers vote, which finds more darts and throws out most false ones.

During a game the camera knows more than one photo can tell, and `tracker.ts` uses it. A new dart can only be where the picture just changed, so a faint sighting there counts, and a worn patch or a sticker that looks like a dart does not. One look per throw is enough, which keeps slow phones quick.

A dart that hits makes the board, and often the phone, wobble for seconds. That must not be mistaken for a person moving, or the score comes late, and not for new darts either. So movement only counts when it is more than neighbouring spots mixing (`motion` in `tracker.ts`), and when two pictures get compared, every edge is allowed to be off by as much as all the edges are (`change.ts`).

When the wires suddenly fit much worse than they did before, the phone was moved or zoomed, and the app looks for the board again. Waiting for a complete mismatch is not enough, because rings look alike: after a zoom of 10 %, half of the search lines still find some wire.

With two phones, each one sees a dart as a line across the board, and the tip is where the two lines cross (`app/src/vision/fuse.ts`).

The networks have about 400,000 weights together and take 0.6 megabytes.

## Why a renderer

Photos with exact labels are rare, and the ones that exist show a few boards, a few sets of darts and mostly friendly angles. `renderer/dartsim.cpp` is a small ray tracer that makes as many as you like, with the exact position of every dart:

- boards: new, faded, chewed up, with many wire, number and colour styles
- darts: torn, folded and missing flights, bent shafts, brass pub darts, darts that droop or stick in at odd angles
- cameras: 0 to 80 degrees off centre, blur, noise, heavy compression, wrong white balance, too dark, too bright
- scenes: hands in front of the board, ring lights, hard shadows, clutter on the wall
- tight groups, where darts cover each other

## Make the models yourself

```sh
pip install -r requirements.txt && sh renderer/build.sh
python -m opendarts_vision.generate --out data/synth --n 7000
python -m opendarts_vision.generate --out data/steep --n 1700 --seed 2 --min-tilt 50 --max-tilt 80
python -m opendarts_vision.generate --out data/group --n 2000 --seed 3 --group 14 --darts 3 --max-tilt 70

D="--synth data/synth --synth data/steep --synth data/group"
python -m opendarts_vision.train board  --out runs/a/board  $D --minutes 9
python -m opendarts_vision.train number --out runs/a/number $D --minutes 4
python -m opendarts_vision.train tip    --out runs/a/tip    $D --minutes 45 --ramp 120000

python -m opendarts_vision.evaluate --models runs/a --synth data/steep --synth data/group
python -m opendarts_vision.export --models runs/a --out ../app/public/models
python -m opendarts_vision.fixtures --models runs/a --out ../app/test/fixtures
```

The networks that ship with the app are in `weights`. They were trained for longer, and fine-tuned on real photos (see [NOTICE](../NOTICE.md)).

Times are for a laptop-class processor with four cores. No graphics card is needed. The trainer uses an NVIDIA card by itself when there is one, and `cloud.py` runs the slow steps on rented machines at [Modal](https://modal.com).
