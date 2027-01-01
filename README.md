# opendarts

Free, open source darts scoring that runs in your phone's browser. Point the phone at the board and throw. It works out where every dart landed, keeps score, and calls it out.

- **Scores by camera.** Any phone with a browser, any steel tip board with a standard face, from almost any angle. Nothing is uploaded: the pictures never leave the phone.
- **22 games.** X01 with legs and sets, five kinds of cricket, Killer, Shanghai, Bob's 27, Halve-It, Golf, checkout drills and more.
- **Bots for every game**, from first timer to world champion.
- **Readable from the line.** The score fills the top of the screen in the colour of whoever is throwing.
- **Second screen and second camera.** Show the score on a TV or tablet, play someone in another house, or let two phones watch the same board so darts cannot hide.
- **Stats that help.** Averages, checkouts, a map of where your darts land, and the best spot to aim for with your own spread.
- **Works offline**, installs to the home screen, no account, no ads.

No board handy? Press "Watch it score" on the home screen. It plays rendered pictures through the real scoring code.

<!-- accuracy -->

## Setting up the phone

Stand it anywhere it can see the whole board. Straight in front is most accurate, but well off to one side is fine and keeps it out of the way of bouncing darts. The app finds the board by itself. Check that the yellow 20 sits on the 20, and throw.

If it ever gets a dart wrong, tap that dart and then tap where it really landed.

What it does by itself:

- **You take your darts out:** the next player is up. Any dart it never saw missed the board and counts as 0.
- **All three missed:** nothing is in the board, but it sees you come to fetch them and counts three misses.
- **A dart falls out before you fetch it:** its points are taken away again. A dart that is only hidden behind another one keeps them.
- **The numbers on your board are worn or missing:** it goes by the ones it can read. With none left it takes the top as 20, tells you, and one tap turns it.

Undo takes back any of these.

## Run it yourself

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
| `app/` | The app: TypeScript, Preact, and a 13 KB neural network engine in C compiled to WebAssembly |
| `vision/` | The ray tracer that makes training pictures, the networks, training and testing. [How it works](vision/README.md) |
| `server/` | The optional relay for rooms. Keeps nothing |

Tests: `npm test` in `app` and `server`, `python -m pytest` in `vision`.

## Help out

The most useful thing you can send is a photo it gets wrong. Open an issue with the picture and the right score.

## Licence and credits

MIT. See [NOTICE](NOTICE.md) for the photo collections used to train and test the models.
