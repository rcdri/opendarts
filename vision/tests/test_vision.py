import json

import numpy as np
import pytest
import torch

from opendarts_vision import align, board, data, export, nets, pipeline, sim
from opendarts_vision.textures import make_texture


@pytest.fixture(scope="module")
def tex():
    return make_texture(0)


def test_scores():
    for p, want in {(0, 0): (25, 2), (0, 12): (25, 1), (0, 102): (20, 3), (0, 165): (20, 2), (0, 130): (20, 1), (165, 0): (6, 2), (0, -130): (3, 1), (0, 175): (0, 0)}.items():
        assert board.score(*p) == want, p


@pytest.mark.parametrize("seed", range(4))
def test_geometry_recovers_the_camera(tex, seed):
    """The outline of the board and the bull must give back the exact camera position, apart from rotation."""
    _, lab = sim.render(seed + 50, tex, max_tilt=75, spp=1)
    H, a = lab["H"], np.linspace(0, 2 * np.pi, 200)
    e = pipeline.fit_ellipse(board.apply_h(H, np.stack([170 * np.cos(a), 170 * np.sin(a)], 1)))
    K = np.linalg.inv(pipeline.homography_from_disc(*e, board.apply_h(H, [[0, 0]])[0])) @ H
    r = np.hypot(*board.apply_h(K, np.stack([100 * np.cos(a), 100 * np.sin(a)], 1)).T)
    assert np.abs(r - 100).max() < .5


def test_same_scene_with_fewer_darts(tex):
    kw = dict(darts=3, hand_prob=0, spp=1, max_tilt=50)
    q = [sim.render(77, tex, show=k, **kw) for k in range(4)]
    assert [len(x[1]["tips"]) for x in q] == [0, 1, 2, 3]
    assert all(np.allclose(x[1]["H"], q[0][1]["H"]) for x in q)
    assert np.allclose(q[1][1]["tips"][0], q[3][1]["tips"][0])


def test_dart_ids_line_up_with_labels(tex):
    _, lab = sim.render(78, tex, darts=3, hand_prob=0, max_tilt=40)
    ids = sim.dart_ids(78, darts=3, hand_prob=0, max_tilt=40)
    for i in np.nonzero(lab["vis"] > .9)[0]:
        x, y = board.apply_h(lab["H"], lab["tips"][i:i + 1])[0].round().astype(int)
        assert (ids[y - 9:y + 10, x - 9:x + 10] == i + 1).any()


@pytest.mark.parametrize("net,shape", [(nets.BoardNet, (3, 64, 64)), (nets.TipNet, (5, 64, 64)), (nets.NumberNet, (3, 32, 32))])
def test_export(net, shape, tmp_path):
    m = net().eval()
    export.save(m, shape, str(tmp_path / "m.odn"))
    b = (tmp_path / "m.odn").read_bytes()
    assert b[:4] == b"ODN1"
    n = int.from_bytes(b[4:8], "little")
    h = json.loads(b[8:8 + n])
    assert h["ops"] and h["outs"]
    export.save(m, shape, str(tmp_path / "again.odn"))  # exporting twice must not change anything
    assert (tmp_path / "again.odn").read_bytes() == b


def test_votes_find_a_hidden_tip():
    """A dart body whose tip has no peak in the score map still yields a tip where the body points."""
    p = pipeline.Pipeline(nets.BoardNet(), nets.TipNet())
    t, d = np.full((3, 240, 240), -9., np.float32), np.full((3, 120, 120), -9., np.float32)
    d[1:] = 0
    for k in range(4, 18):  # a shaft running away from (200, 200)
        x, y = 50 + k, 50 - k
        for o in range(-2, 4):
            d[:, y, x + o] = [5, (200 - (x + o + .5) * 4) / 32, (200 - (y + .5) * 4) / 32]
    tips, conf = p.decode(t, d)
    assert len(tips) == 1 and np.hypot(*(tips[0] - 200)) < 1
    assert np.allclose(p.axes[0], [.707, -.707], atol=.08)


def test_targets_have_one_peak_per_dart():
    heat, *_ = data.tip_targets(np.array([[100.3, 60.7], [200, 200]]), [1, 1], 320)
    assert (np.asarray(heat).squeeze() > .7).sum() >= 2


def test_models_are_small():
    assert sum(p.numel() for m in (nets.BoardNet, nets.TipNet, nets.NumberNet) for p in m().parameters()) < 500_000


torch.set_num_threads(1)


def test_alignment_reference_matches_the_picture(tex):
    """With perfect alignment the template sits exactly on the board: dark sectors dark, rings coloured."""
    import cv2
    im, lab = sim.render(91, tex, darts=0, hand_prob=0, max_tilt=20, junk=0)
    flat = cv2.warpPerspective(im, board.rect_matrix() @ np.linalg.inv(lab["H"]), (480, 480)).astype(float)
    t = board.template()
    light, colour = flat.mean(2), flat.max(2) - flat.min(2)
    assert light[(t[0] > .99) & (t[1] < .01)].mean() < .6 * light[(t[0] < .01) & (t[1] < .01)].mean()
    assert colour[t[1] > .99].mean() > 1.5 * colour[t[1] < .01].mean()
    assert np.allclose(t[:, :, 1:], t[:, :, :0:-1], atol=.02)  # mirroring changes nothing


@pytest.mark.parametrize("seed", range(3))
def test_alignment_fixes_a_wrong_start(tex, seed):
    import cv2
    im, lab = sim.render(seed + 130, tex, hand_prob=0, max_tilt=55, darts=3)
    J = data.jitter_h(np.random.default_rng(seed), 1.0)
    K = lab["H"] @ J
    for reach in ((13, 7, 4, 3), (5, 3)):
        G, q = align.align(pipeline.Pipeline.flatten(im[..., ::-1].copy(), K), reach)
        K = K @ G
    a = np.radians(np.arange(0, 360, 30))
    p = 165 * np.stack([np.sin(a), np.cos(a)], 1)
    assert np.hypot(*(board.apply_h(np.linalg.inv(K) @ lab["H"], p) - p).T).max() < 3


class Reader(torch.nn.Module):
    """A pretend number reader: knows the answers for some sectors, can't read the rest."""

    def __init__(self, turn, readable, lies=None):
        super().__init__()
        self.turn, self.readable, self.lies = turn, readable, lies or {}

    def forward(self, x):
        o = torch.zeros(20, 21)
        o[:, 20] = 6  # "nothing there"
        for k in self.readable:
            n = board.SECTORS[(k + self.turn) % 20]
            o[k, 20], o[k, self.lies.get(n, n) - 1] = 0, 9
        return o


@pytest.mark.parametrize("turn,readable,tilt,want", [
    (0, [], 0, 0),            # no numbers at all: the board hangs upright
    (0, [], 12, 0),           # no numbers, phone not quite level
    (10, [], 0, 0),           # nothing readable, so the reader's view cannot matter
    (10, range(20), 0, 10),   # clear numbers beat "upright": the phone is upside down
    (2, [2, 7, 11, 16], 0, 2),  # four readable numbers are enough for a crooked board
    (2, [2], 0, 0),           # one lone reading is not
    (1, range(20), 0, 1),     # the number ring was turned, so the 20 is on a light sector
    (0, [], 18, 0),           # a crooked phone is no reason to believe that
])
def test_orientation_with_missing_numbers(turn, readable, tilt, want):
    p = pipeline.Pipeline(nets.BoardNet(), nets.TipNet(), Reader(turn, readable))
    H = np.array([[1., 0, 240], [0, -1, 240], [0, 0, 1]]) @ pipeline.rot(np.radians(tilt))
    K, _, read = p.orient(np.zeros((480, 480, 3), np.uint8), H)
    a = np.linalg.inv(H) @ K
    assert round(np.degrees(np.arctan2(a[1, 0], a[0, 0])) / 18) % 20 == want
    assert read == (len(readable) > 2)


def test_a_confirmed_rotation_is_remembered():
    p = pipeline.Pipeline(nets.BoardNet(), nets.TipNet(), Reader(0, []))
    H = np.array([[1., 0, 240], [0, -1, 240], [0, 0, 1]])
    side = pipeline.rot(np.radians(72))
    K, _, _ = p.orient(np.zeros((480, 480, 3), np.uint8), H, up=(np.sin(np.radians(72)), -np.cos(np.radians(72))), sure=True)
    d = board.apply_h(K, [[0, 100]])[0] - 240
    assert np.allclose(d / 100, (np.sin(np.radians(72)), -np.cos(np.radians(72))), atol=.01), side


@pytest.mark.parametrize("turn", range(20))
@pytest.mark.parametrize("lies", [
    {14: 1},                                                          # the 4 fell off the 14, so there are two 1s
    {n: 1 for n in range(10, 20)} | {20: 2},                          # every second digit fell off
    {6: 9, 9: 6, 16: 19, 19: 16},                                     # read upside down
])
def test_numbers_that_lost_a_digit(turn, lies):
    p = pipeline.Pipeline(nets.BoardNet(), nets.TipNet(), Reader(turn, range(20), lies))
    H = np.array([[1., 0, 240], [0, -1, 240], [0, 0, 1]])
    K, margin, read = p.orient(np.zeros((480, 480, 3), np.uint8), H)
    a = np.linalg.inv(H) @ K
    assert round(np.degrees(np.arctan2(a[1, 0], a[0, 0])) / 18) % 20 == turn
    assert read and margin > (4 if turn % 2 else 8)


@pytest.mark.parametrize("seed", range(4))
def test_a_turned_number_ring_is_noticed(tex, seed):
    im, lab = sim.render(seed + 300, tex, hand_prob=0, max_tilt=50, darts=3)
    for k in range(4):  # one number further each time, so the 20 is on a light sector every other time
        x = pipeline.Pipeline.flatten(im[..., ::-1].copy(), lab["H"] @ pipeline.rot(np.radians(18 * k)))
        assert pipeline.ring_turned(x) == bool(k % 2)
        assert pipeline.ring_turned(np.clip(x * .5 + [90, 40, 0], 0, 255).astype(np.uint8)) == bool(k % 2)  # dim and tinted light
