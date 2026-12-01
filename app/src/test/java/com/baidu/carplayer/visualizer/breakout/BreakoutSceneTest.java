package com.baidu.carplayer.visualizer.breakout;

import org.junit.Test;

import java.util.Random;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class BreakoutSceneTest {
    @Test public void ballNeverFallsBelowPaddleUnderRandomAudio() {
        BreakoutScene scene = new BreakoutScene();
        scene.setAspect(.6f);
        BreakoutScene.Audio a = new BreakoutScene.Audio();
        Random random = new Random(7);
        for (int i = 0; i < 20000; i++) {
            a.bass = random.nextFloat();
            a.mid = random.nextFloat();
            a.treble = random.nextFloat();
            a.volume = random.nextFloat();
            a.centroid = random.nextFloat();
            a.flux = random.nextFloat();
            a.beatPosition = i * .02;
            a.beatConfidence = .8f;
            a.periodMs = 480f;
            a.peak = random.nextFloat() > .97f;
            scene.update(1f / 60f, a);
            for (BreakoutScene.Ball b : scene.balls()) {
                if (!b.active) continue;
                assertTrue("ball escaped bottom: " + b.y,
                        b.y <= scene.aspect() - BreakoutScene.BALL_R + 1e-4f);
                assertTrue("ball escaped top: " + b.y, b.y >= -1e-4f);
            }
        }
    }

    @Test public void predictUnfoldsSideWallReflections() {
        BreakoutScene scene = new BreakoutScene();
        scene.setAspect(.6f);
        BreakoutScene.Ball b = scene.balls()[0];
        b.x = .2f; b.y = .3f; b.vx = .2f; b.vy = .4f;
        float top = .6f - BreakoutScene.PADDLE_MARGIN - BreakoutScene.BALL_R;
        float t = (top - b.y) / b.vy;
        assertEquals(.2f + .2f * t, scene.predictLanding(b), 1e-4f);

        b.vx = 1.6f;
        float u = .2f + 1.6f * t;
        float expected = 2f * (1f - BreakoutScene.BALL_R) - u;
        assertEquals(expected, scene.predictLanding(b), 1e-4f);
    }

    @Test public void formationsUseDifferentMasks() {
        int grid = count(BreakoutScene.F_GRID);
        int diamond = count(BreakoutScene.F_DIAMOND);
        int arch = count(BreakoutScene.F_ARCH);
        int wave = count(BreakoutScene.F_WAVE);
        assertEquals(BreakoutScene.BRICK_COUNT, grid);
        assertEquals(BreakoutScene.BRICK_COUNT, count(BreakoutScene.F_RING));
        assertEquals(BreakoutScene.BRICK_COUNT, count(BreakoutScene.F_SPECTRUM));
        assertTrue(diamond > 0 && diamond < grid);
        assertTrue(arch > 0 && arch < grid);
        assertTrue(wave > 0 && wave < grid);
    }

    @Test public void splitNeverExceedsBallCap() {
        BreakoutScene scene = new BreakoutScene();
        BreakoutScene.Audio a = new BreakoutScene.Audio();
        a.treble = .9f; a.bass = .5f; a.volume = .5f;
        a.beatConfidence = .9f; a.periodMs = 500f;
        for (int i = 0; i < 1200; i++) {
            a.peak = i % 60 == 0;
            a.beatPosition = i * .03;
            scene.update(1f / 60f, a);
            int active = 0;
            for (BreakoutScene.Ball b : scene.balls()) if (b.active) active++;
            assertTrue(active <= BreakoutScene.MAX_BALLS);
        }
    }

    @Test public void bassHeavyBeatProducesChopWithLowerSpeed() {
        BreakoutScene scene = tuned(.95f, .05f, .2f, .9f);
        BreakoutScene.Ball b = placeAtPaddle(scene, 0f);
        scene.update(1f / 60f, tunedAudio(.95f, .05f, .2f, .9f));
        assertEquals(BreakoutScene.SHOT_CHOP, scene.paddle().shotType);
        assertTrue("chop should slow the ball: " + b.speedScale, b.speedScale < .95f);
        assertTrue(b.spin == 0f);
    }

    @Test public void trebleHeavyAudioProducesSpinWithSideRotation() {
        BreakoutScene scene = tuned(.05f, .95f, .85f, .9f);
        BreakoutScene.Ball b = placeAtPaddle(scene, .6f);
        scene.update(1f / 60f, tunedAudio(.05f, .95f, .85f, .9f));
        assertEquals(BreakoutScene.SHOT_SPIN, scene.paddle().shotType);
        assertTrue("spin should be applied: " + b.spin, Math.abs(b.spin) > .01f);

        // 侧旋在飞行中造成横向偏移，并随时间衰减。
        b.spin = .1f; b.vx = 0f; b.x = .5f;
        float x0 = b.x;
        BreakoutScene.Audio idle = new BreakoutScene.Audio();
        idle.beatConfidence = 0f;
        for (int i = 0; i < 10; i++) scene.update(1f / 60f, idle);
        assertTrue("spin should curve trajectory: " + b.x, b.x > x0 + .005f);
        assertTrue("spin should decay: " + b.spin, b.spin < .1f);
    }

    @Test public void losingLastBallEndsRoundBeforeRestarting() {
        BreakoutScene scene = new BreakoutScene();
        BreakoutScene.Ball ball = scene.balls()[0];
        ball.x = .2f;
        ball.y = scene.aspect() - BreakoutScene.BALL_R;
        ball.vx = 0f;
        ball.vy = .3f;
        BreakoutScene.Audio audio = new BreakoutScene.Audio();
        scene.update(BreakoutScene.STEP, audio);
        assertFalse(ball.active);
        for (int i = 0; i < 60; i++) scene.update(BreakoutScene.STEP, audio);
        assertFalse(ball.active);
        for (int i = 0; i < 100; i++) scene.update(BreakoutScene.STEP, audio);
        assertTrue(ball.active);
    }

    @Test public void paddleContactOffsetSetsBounceDirection() {
        for (float offset : new float[]{-.6f, 0f, .6f}) {
            BreakoutScene scene = new BreakoutScene();
            BreakoutScene.Ball ball = placeAtPaddle(scene, offset);
            scene.update(BreakoutScene.STEP, new BreakoutScene.Audio());
            assertTrue(ball.vy < 0f);
            if (offset == 0f) {
                assertTrue(Math.abs(ball.vx) < .02f);
            } else {
                assertEquals(Math.signum(offset), Math.signum(ball.vx), 0f);
            }
        }
    }

    @Test public void prioritizesMultiballUntilBallPoolIsFullAndFavorsReachInEndgame() {
        BreakoutScene scene = new BreakoutScene();
        BreakoutScene.Brick[] bricks = scene.bricks();
        for (BreakoutScene.Brick brick : bricks) brick.alive = false;
        for (int i = 0; i < 6; i++) {
            BreakoutScene.Brick brick = bricks[i];
            brick.alive = true;
            brick.x = i < 3 ? .4f : .6f;
            brick.y = .3f - (i % 3) * .04f;
            brick.type = BreakoutScene.ITEM_NONE;
        }
        bricks[0].type = BreakoutScene.ITEM_MULTI;
        bricks[3].type = BreakoutScene.ITEM_WIDE;
        assertEquals(bricks[0], scene.chooseBrick(.5f, .55f, 1.05f));
        for (BreakoutScene.Ball ball : scene.balls()) ball.active = true;
        assertEquals(bricks[3], scene.chooseBrick(.5f, .55f, 1.05f));
        bricks[5].alive = false;
        bricks[0].x = .33f;
        assertEquals(bricks[1], scene.chooseBrick(.4f, .55f, 1.05f));
    }

    @Test public void missingOneBallDoesNotEndMultiballOrBreakBricks() {
        BreakoutScene scene = new BreakoutScene();
        BreakoutScene.Ball ball = scene.balls()[0];
        ball.x = .8f;
        ball.y = scene.aspect() - BreakoutScene.BALL_R;
        ball.vy = .3f;
        BreakoutScene.Ball other = scene.balls()[1];
        other.active = true;
        other.x = .5f;
        other.y = .4f;
        other.vy = -.3f;
        int before = aliveBricks(scene);
        scene.update(BreakoutScene.STEP, new BreakoutScene.Audio());
        assertFalse(ball.active);
        assertTrue(other.active);
        assertEquals(before, aliveBricks(scene));
    }

    private static BreakoutScene tuned(float bass, float treble,
                                       float centroid, float confidence) {
        BreakoutScene scene = new BreakoutScene();
        scene.setAspect(.6f);
        for (BreakoutScene.Ball b : scene.balls()) b.active = false;
        BreakoutScene.Audio a = tunedAudio(bass, treble, centroid, confidence);
        for (int i = 0; i < 60; i++) {
            a.beatPosition = i * .05;
            scene.update(1f / 60f, a);
        }
        return scene;
    }

    private static BreakoutScene.Audio tunedAudio(float bass, float treble,
                                                  float centroid, float confidence) {
        BreakoutScene.Audio a = new BreakoutScene.Audio();
        a.bass = bass; a.mid = .3f; a.treble = treble; a.volume = .6f;
        a.centroid = centroid; a.beatConfidence = confidence; a.periodMs = 500f;
        return a;
    }

    private static BreakoutScene.Ball placeAtPaddle(BreakoutScene scene, float offset) {
        BreakoutScene.Ball b = scene.balls()[0];
        b.active = true;
        b.x = scene.paddle().x + scene.paddle().width * .5f * offset;
        b.y = scene.aspect() - BreakoutScene.PADDLE_MARGIN - BreakoutScene.BALL_R * .4f;
        b.vx = 0f; b.vy = .3f; b.speedScale = 1f; b.spin = 0f;
        return b;
    }

    @Test public void strongBeatEnablesPiercing() {
        BreakoutScene scene = new BreakoutScene();
        scene.setAspect(.6f);
        BreakoutScene.Audio a = new BreakoutScene.Audio();
        a.mid = .3f; a.treble = .1f; a.volume = .6f;
        a.beatConfidence = .9f; a.periodMs = 500f;
        for (int i = 0; i < 45; i++) {
            boolean surge = i >= 21;
            a.bass = surge ? .95f : .3f;
            a.flux = surge ? .9f : 0f;
            a.beatPosition = i * .05;
            scene.update(1f / 60f, a);
        }
        assertTrue(scene.piercing());
    }

    @Test public void treblePeakEnablesChainBlast() {
        BreakoutScene scene = new BreakoutScene();
        scene.setAspect(.6f);
        BreakoutScene.Audio a = new BreakoutScene.Audio();
        a.treble = .9f; a.bass = .1f; a.volume = .6f; a.periodMs = 500f;
        for (int i = 0; i < 60; i++) {
            a.beatPosition = i * .05;
            scene.update(1f / 60f, a);
        }
        a.peak = true;
        scene.update(1f / 60f, a);
        assertTrue(scene.chaining());
    }

    @Test public void lowLevelMidrangeLightsGlyphBricks() {
        BreakoutScene scene = new BreakoutScene();
        scene.setGlyph(GlyphPattern.generate(2L, 92, GlyphFont.indexOf('A'), 7));
        BreakoutScene.Audio audio = new BreakoutScene.Audio();
        assertTrue(scene.ghostBricks());

        audio.volume = .009f;
        audio.mid = .028f;
        for (int i = 0; i < 60; i++) scene.update(1f / 60f, audio);
        assertTrue(!scene.ghostBricks());

        audio.volume = audio.mid = 0f;
        for (int i = 0; i < 90; i++) scene.update(1f / 60f, audio);
        assertTrue(scene.ghostBricks());
    }

    @Test public void trebleAloneMakesGlyphBricksCollidable() {
        BreakoutScene scene = new BreakoutScene();
        scene.setGlyph(GlyphPattern.generate(2L, 92, GlyphFont.indexOf('A'), 7));
        BreakoutScene.Audio audio = new BreakoutScene.Audio();
        audio.treble = .05f;
        for (int i = 0; i < 60; i++) scene.update(1f / 60f, audio);
        assertTrue(!scene.ghostBricks());
    }

    @Test public void lastBrickClearsThroughPaddleContact() {
        BreakoutScene scene = new BreakoutScene();
        scene.setAspect(.27f);
        for (BreakoutScene.Brick brick : scene.bricks()) brick.alive = false;
        BreakoutScene.Brick brick = scene.bricks()[0];
        brick.alive = true;
        brick.x = .32f;
        brick.y = .06f;
        brick.type = BreakoutScene.ITEM_NONE;
        BreakoutScene.Ball ball = scene.balls()[0];
        ball.x = .49f;
        ball.y = .06f;
        ball.vx = 0f;
        ball.vy = .3f;
        for (int i = 0; i < 35; i++) {
            scene.update(BreakoutScene.STEP, new BreakoutScene.Audio());
            assertEquals("paddle cannot pull an airborne ball", 0f, ball.vx, 1e-6f);
        }
        for (int i = 0; i < 1200 && brick.alive && aliveBricks(scene) == 1; i++) {
            scene.update(BreakoutScene.STEP, new BreakoutScene.Audio());
        }
        assertTrue("last brick should break and advance to the next board", aliveBricks(scene) > 1);
    }

    @Test public void clearingGlyphChangesTheNextBoardInARepeatableOrder() {
        GlyphPattern.Spec opening = GlyphPattern.generate(2L, 92, GlyphFont.indexOf('A'), 7);
        BreakoutScene first = new BreakoutScene();
        BreakoutScene replay = new BreakoutScene();
        first.setGlyph(opening);
        replay.setGlyph(opening);
        BreakoutScene.Audio audio = new BreakoutScene.Audio();
        for (int round = 0; round < GlyphFont.SIZE; round++) {
            int[] previous = occupiedCells(first);
            for (BreakoutScene.Brick brick : first.bricks()) brick.alive = false;
            for (BreakoutScene.Brick brick : replay.bricks()) brick.alive = false;
            first.update(BreakoutScene.STEP, audio);
            replay.update(BreakoutScene.STEP, audio);
            int[] next = occupiedCells(first);
            assertTrue(!java.util.Arrays.equals(previous, next));
            assertTrue(next.length > 0 && next.length <= GlyphPattern.MAX_BRICKS);
            org.junit.Assert.assertArrayEquals(next, occupiedCells(replay));
            first.reset();
            org.junit.Assert.assertArrayEquals(next, occupiedCells(first));
        }
    }

    private static int[] occupiedCells(BreakoutScene scene) {
        int[] cells = new int[aliveBricks(scene)];
        int i = 0;
        for (BreakoutScene.Brick brick : scene.bricks()) {
            if (brick.alive) cells[i++] = brick.row * 24 + brick.col;
        }
        return cells;
    }

    @Test public void threatBallPrefersSoonestArrival() {
        BreakoutScene scene = new BreakoutScene();
        scene.setAspect(.6f);
        BreakoutScene.Ball near = scene.balls()[0];
        BreakoutScene.Ball far = scene.balls()[1];
        near.active = far.active = true;
        // near 更快到达挡板线
        near.y = scene.aspect() - .2f; near.vy = .3f;
        far.y = scene.aspect() - .5f; far.vy = .3f;
        assertTrue(scene.threatBall() == near);

        far.vy = 1f;
        assertTrue(scene.threatBall() == far);
    }

    @Test public void paddleCatchesTwoCloseLandingsTogether() {
        BreakoutScene scene = new BreakoutScene();
        float top = scene.aspect() - BreakoutScene.PADDLE_MARGIN;
        for (int i = 0; i < 2; i++) {
            BreakoutScene.Ball ball = scene.balls()[i];
            ball.active = true;
            ball.x = .46f + .12f * i;
            ball.y = top - .09f;
            ball.vx = 0f;
            ball.vy = .3f;
        }
        BreakoutScene.Audio audio = new BreakoutScene.Audio();
        for (int i = 0; i < 30; i++) scene.update(BreakoutScene.STEP, audio);
        for (int i = 0; i < 2; i++) {
            assertTrue(scene.balls()[i].active);
            assertTrue(scene.balls()[i].vy < 0f);
        }
    }

    @Test public void smartSteeringNeverDropsBall() {
        BreakoutScene scene = new BreakoutScene();
        scene.setAspect(.6f);
        BreakoutScene.Audio a = new BreakoutScene.Audio();
        a.beatConfidence = 0f;
        for (int i = 0; i < 6000; i++) {
            a.beatPosition = i * .02;
            scene.update(1f / 60f, a);
            for (BreakoutScene.Ball b : scene.balls()) {
                if (!b.active) continue;
                assertTrue("ball escaped: " + b.y,
                        b.y <= scene.aspect() - BreakoutScene.BALL_R + 1e-4f);
            }
        }
    }

    @Test public void strongBeatsDoNotWidenPaddle() {
        BreakoutScene scene = new BreakoutScene();
        scene.balls()[0].active = false;
        BreakoutScene.Audio audio = new BreakoutScene.Audio();
        audio.beatConfidence = .95f;
        for (int beat = 0; beat <= 8; beat++) {
            audio.beatPosition = beat;
            scene.update(BreakoutScene.STEP, audio);
        }
        assertEquals(8L, scene.beatCount());
        assertFalse(scene.wideActive());
        assertEquals(.16f, scene.paddle().width, 1e-5f);
    }

    @Test public void wideBrickWidensPaddleForEightSeconds() {
        BreakoutScene scene = hitItem(BreakoutScene.ITEM_WIDE);
        for (BreakoutScene.Ball ball : scene.balls()) ball.active = false;
        BreakoutScene.Audio audio = new BreakoutScene.Audio();
        for (int i = 0; i < 79; i++) scene.update(.05f, audio);
        assertTrue(scene.wideActive());
        assertEquals(.16f * 1.55f, scene.paddle().width, 1e-4f);
        for (int i = 0; i < 80; i++) scene.update(.05f, audio);
        assertTrue(scene.wideActive());
        scene.update(.05f, audio);
        scene.update(.05f, audio);
        assertFalse(scene.wideActive());
        for (int i = 0; i < 25; i++) scene.update(.05f, audio);
        assertEquals(.16f, scene.paddle().width, 1e-4f);
    }

    @Test public void itemBricksApplyTheirEffects() {
        assertTrue(hitItem(BreakoutScene.ITEM_SLOW).slowActive());
        assertTrue(hitItem(BreakoutScene.ITEM_FAST).fastActive());
        assertTrue(hitItem(BreakoutScene.ITEM_WIDE).wideActive());
        assertTrue(hitItem(BreakoutScene.ITEM_NARROW).narrowActive());
        BreakoutScene multi = hitItem(BreakoutScene.ITEM_MULTI);
        int active = 0;
        for (BreakoutScene.Ball b : multi.balls()) if (b.active) active++;
        assertTrue("multi ball should split: " + active, active >= 3);
    }

    private static BreakoutScene hitItem(int type) {
        BreakoutScene scene = new BreakoutScene();
        scene.setAspect(.6f);
        for (BreakoutScene.Brick brick : scene.bricks()) {
            if (brick.type != type) continue;
            BreakoutScene.Ball b = scene.balls()[0];
            b.active = true;
            b.x = brick.x; b.y = brick.y;
            b.vx = 0f; b.vy = -.4f; b.spin = 0f; b.speedScale = 1f;
            BreakoutScene.Audio a = new BreakoutScene.Audio();
            a.beatConfidence = 0f;
            scene.update(1f / 60f, a);
            return scene;
        }
        throw new AssertionError("missing item brick type " + type);
    }

    private static int aliveBricks(BreakoutScene scene) {
        int n = 0;
        for (BreakoutScene.Brick b : scene.bricks()) if (b.alive) n++;
        return n;
    }

    private static int count(int formation) {
        int n = 0;
        for (int row = 0; row < BreakoutScene.ROWS; row++) {
            for (int col = 0; col < BreakoutScene.COLS; col++) {
                if (BreakoutScene.formationMask(formation, col, row)) n++;
            }
        }
        return n;
    }

    /** 任何阵型下，砖块都不应互相叠压（环阵内圈曾因砖宽固定而重叠）。 */
    @Test public void bricksDoNotOverlapInAnyFormation() {
        for (int f = 0; f < BreakoutScene.FORMATIONS; f++) {
            BreakoutScene scene = new BreakoutScene();
            scene.setAspect(348f / 1280f);   // 车机可视区 1280x348
            scene.reset();
            scene.forceFormation(f);
            BreakoutScene.Brick[] list = scene.bricks();
            for (int i = 0; i < list.length; i++) {
                if (!list[i].alive) continue;
                for (int j = i + 1; j < list.length; j++) {
                    if (!list[j].alive) continue;
                    float dx = Math.abs(list[i].x - list[j].x);
                    float dy = Math.abs(list[i].y - list[j].y);
                    float needX = (list[i].w + list[j].w) * .5f;
                    float needY = (list[i].h + list[j].h) * .5f;
                    assertTrue("formation " + f + " overlap: ["
                                    + list[i].x + "," + list[i].y + " w" + list[i].w + " h" + list[i].h
                                    + "] vs [" + list[j].x + "," + list[j].y + " w" + list[j].w
                                    + " h" + list[j].h + "]",
                            dx >= needX * .96f || dy >= needY * .96f);
                }
            }
        }
    }
}
