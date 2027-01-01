# How opendarts sees darts

A photo goes in, a score comes out, in four steps. Everything after step 1 happens in board millimetres, so the camera angle stops mattering.

1. **Find the board.** `BoardNet` looks at a 256 x 256 copy of the picture and marks the scoring area and the bull. The outline of a circle plus the image of its centre pin down the camera position exactly, except for how the board is turned. The black and white pattern narrows that to ten options.
2. **Flatten it.** The board is redrawn as if seen from straight ahead, 480 x 480 pixels.
3. **Find the darts.** `TipNet` does three jobs at once:
   - marks where points enter the board, to a fraction of a pixel
   - marks every dart body, and has each piece of body point at its own tip. Bodies confirm tips, and when a tip is hidden behind another dart, the visible part of its body still says where it is
   - measures how far the flattened board is off, so the position is corrected on every look
4. **Read the numbers.** `NumberNet` reads the number ring to choose between the ten options from step 1, so a board that hangs crooked or a phone lying on its side still works.

The three networks have about 400,000 weights together and take under half a megabyte.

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
python -m opendarts_vision.generate --out data/steep --n 2500 --seed 2 --min-tilt 50 --max-tilt 80
python -m opendarts_vision.generate --out data/group --n 2500 --seed 3 --group 14 --darts 3 --max-tilt 70

D="--synth data/synth --synth data/steep --synth data/group"
python -m opendarts_vision.train board  --out runs/a/board  $D --minutes 12
python -m opendarts_vision.train number --out runs/a/number $D --minutes 5
python -m opendarts_vision.train tip    --out runs/a/tip    $D --minutes 55

python -m opendarts_vision.evaluate --models runs/a --synth data/steep --synth data/group
python -m opendarts_vision.export --models runs/a --out ../app/public/models
python -m opendarts_vision.fixtures --models runs/a --out ../app/test/fixtures
```

Times are for a laptop-class processor with four cores. No graphics card is needed.
