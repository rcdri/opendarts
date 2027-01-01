# opendarts

Free, open source darts scoring with your phone's camera. Point the phone at the board and throw. It works out where every dart landed, keeps score, and calls it out.

**Android:** download the APK from [Releases](https://github.com/rcdri/opendarts/releases) and open it on your phone. Works on Android 6 and later.

**iPhone, laptop, TV:** use the web version, which has the same games and the same scoring. See [Run it yourself](#run-it-yourself).

- **Scores by camera.** Old and cheap phones included, any steel tip board with a standard face, from the front or from the side. Nothing is uploaded: the pictures never leave the phone.
- **22 games.** X01 with legs and sets, five kinds of cricket, Killer, Shanghai, Bob's 27, Halve-It, Golf, checkout drills and more.
- **Bots for every game**, from first timer to world champion.
- **Readable from the line.** The score fills the top of the screen in the colour of whoever is throwing.
- **Second screen and second camera.** Show the score on a TV or tablet, play someone in another house, or let two phones watch the same board so darts cannot hide.
- **Stats that help.** Averages, checkouts, a map of where your darts land, and the best spot to aim for with your own spread.
- **Works offline**, no account, no ads.

No board handy? Press "Watch it score" on the home screen. It plays rendered pictures through the real scoring code.

## How accurate is it?

Good enough to play with, not perfect. Expect to fix a dart now and then. All of this was measured on pictures the networks never trained on, and a picture only counts as right when the total is exactly right.

| What it was given | Exactly right |
|---|---|
| DeepDarts test photos, straight in front (1,999 photos) | 93 % |
| DeepDarts test photos, a second setup with other angles (149 photos) | 81 % |
| Real turns filmed by a phone, scored dart by dart as in a game (133 turns) | 77 % of turns, 87 % of darts |
| The same phone photos, each read on its own (399 photos) | 68 % |
| Rendered boards seen from 50 to 80 degrees to the side (338 pictures) | 48 % |
| Rendered tight groups, where most darts touch or hide each other (400 pictures) | 16 %, and 52 % of darts |

What that means for you: put the phone as close to straight in front as you can, and spread your darts. A steep angle and a tight group are what it gets wrong most. A second phone on the other side helps with both.

The rules for live play were tuned on the same phone turns they are measured on, so a new setup may do a little worse.


## Setting up the phone

Stand it anywhere it can see the whole board. Straight in front is most accurate, but well off to one side is fine and keeps it out of the way of bouncing darts. The app finds the board by itself. Check that the yellow 20 sits on the 20, and throw.

If the board is small in the picture, zoom in until it nearly fills it. "Zoom to fit" does that for you. Zooming further does not help, because the numbers have to stay in view.

If it ever gets a dart wrong, tap that dart and then tap where it really landed.

What it does by itself:

- **You take your darts out:** the next player is up. Any dart it never saw missed the board and counts as 0.
- **All three missed:** with nothing in the board it can't tell you from someone walking past, so it asks. Press Skip.
- **A dart falls out before you fetch it:** its points are taken away again. A dart that is only hidden behind another one keeps them.
- **The numbers on your board are worn or missing:** it goes by the ones it can read. With none left it takes the top as 20, tells you, and one tap turns it.

Undo takes back any of these.

## Run it yourself

### The Android app

You need a Java development kit (17 or later) and the [Android SDK](https://developer.android.com/studio).

```sh
cd android && ./gradlew :app:installDebug     # with a phone plugged in
```

To publish a release, push a tag such as `v1.2.3`, or run the `release` workflow on GitHub and type the version. It tests the app, builds the APK and puts it on the Releases page.

### The web version

You need [Node](https://nodejs.org) 22 or later.

```sh
cd app && npm install && npm run build
cd ../server && npm install && npm start     # http://localhost:8080
```

Browsers only allow the camera on `https` pages (and on `localhost`), so to use a phone, put the app somewhere with https:

- **GitHub Pages:** turn Pages on for your fork and run the `pages` workflow. Everything works except rooms.
- **Cloudflare:** `cd server/cloudflare && npx wrangler deploy`. App and rooms on one address.
- **Your own server:** run `server/server.js` behind any proxy that adds https.

## What is in here

| Folder | What it is |
|---|---|
| `android/` | The Android app in Kotlin. `core` has the games and the vision code, and the neural network engine in C. `app` has the screens and the camera |
| `app/` | The web version: TypeScript, Preact, and the same neural network engine compiled to WebAssembly. Also holds the trained networks |
| `vision/` | The ray tracer that makes training pictures, the networks, training and testing. [How it works](vision/README.md) |
| `server/` | The optional relay for rooms. Keeps nothing |

Tests: `./gradlew test` in `android`, `npm test` in `app` and `server`, `python -m pytest` in `vision`. The games and the dart tracker exist in Kotlin and in TypeScript. Recorded sessions make sure both do exactly the same.

## Help out

The most useful thing you can send is a photo it gets wrong. Open an issue with the picture and the right score.

## Authors

[rcdri](https://github.com/rcdri), whose idea and dartboard it is, and [Claude](https://claude.com/claude-code), who wrote the code.

## Licence and credits

MIT, except the caller's voice. That is Kasane Teto, by Mayo Oyamano and TWINDRILL, and is free for non-commercial use only. See [NOTICE](NOTICE.md) for her terms and for the photo collections used to train and test the models.
