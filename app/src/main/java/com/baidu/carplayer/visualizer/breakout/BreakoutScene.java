package com.baidu.carplayer.visualizer.breakout;

/**
 * 音乐驱动打砖块的纯 Java 场景仿真。不依赖 Android 类，可在 JVM 上单测。
 *
 * <p>坐标：x ∈ [0,1]，y ∈ [0,aspect]，y 向下；aspect = 视图高/宽，
 * 这样圆在任意屏幕上都是圆。固定步长 1/120s 推进，音频事件在每帧更新一次。
 *
 * <p>挡板预测落点并移动到接球位置。接触偏移决定反弹角度，漏接时球出局。
 */
public final class BreakoutScene {
    public static final int COLS = 10;
    public static final int ROWS = 5;
    public static final int BRICK_COUNT = COLS * ROWS;
    public static final int MAX_BALLS = 5;
    public static final int TRAIL = 6;
    public static final int MAX_SHOCKS = 16;
    public static final int FORMATIONS = 6;
    public static final float BALL_R = .006f;
    /** 挡板中心距底边的距离（y 向下为正）。越小挡板越靠下，砖块可用高度越大。 */
    public static final float PADDLE_MARGIN = 0.035f;
    /** 砖块区在场景中的纵向范围（相对 aspect 的比例），顶部起点与终点。 */
    public static final float BRICK_TOP = 0.045f;
    public static final float BRICK_SPAN = 0.475f;
    /** 砖墙纵向中心（相对 aspect），瞄准逻辑用它当目标高度。 */
    public static final float BRICK_CENTER = BRICK_TOP + BRICK_SPAN * 0.5f;
    public static final float STEP = 1f / 120f;
    public static final float BASE_SPEED = 0.42f;

    public static final int F_GRID = 0, F_DIAMOND = 1, F_ARCH = 2,
            F_WAVE = 3, F_RING = 4, F_SPECTRUM = 5;

    /** 大本营回击类型：常规推挡、削球、搓球、救球。 */
    public static final int SHOT_DRIVE = 0, SHOT_CHOP = 1,
            SHOT_SPIN = 2, SHOT_SAVE = 3;

    /** 道具砖类型：减速、加速、挡板加宽、挡板变窄、分身多球。 */
    public static final int ITEM_NONE = 0, ITEM_SLOW = 1, ITEM_FAST = 2,
            ITEM_WIDE = 3, ITEM_NARROW = 4, ITEM_MULTI = 5;

    public static final class Audio {
        public float bass, mid, treble, volume, centroid, flux;
        public double beatPosition = Double.NaN;
        public float beatConfidence, periodMs = 500f;
        public boolean peak;
    }

    public static final class Ball {
        public boolean active;
        public float x, y, vx, vy;
        public float speedScale = 1f;
        /** 侧旋：飞行中的横向加速度，随时间衰减；撞墙时反向衰减。 */
        public float spin;
        public final float[] trailX = new float[TRAIL];
        public final float[] trailY = new float[TRAIL];
    }

    public static final class Brick {
        public boolean alive;
        public int col, row, band, type;
        public float x, y, targetX, targetY, w, h;
    }

    public static final class Shock {
        public boolean active;
        public float x, y, age;
        public float scale = 1f;
    }

    public static final class Paddle {
        public float x = .5f, v, width = .16f, targetWidth = .16f;
        public int shotType = SHOT_DRIVE;
        /** 本次回击动作的残留时间，供渲染器做光效。 */
        public float shotTimer;
        /** 扑救强度 0..1，>0.45 时回击判为救球。 */
        public float dash;
    }

    private float aspect = .6f;
    private float accumulator, time, colorT, rescueFlash;
    private static final float RESTART_DELAY = 1.2f;
    private static final float PADDLE_MAX_SPEED = 1.8f;
    private float restartAt;
    private float emaBass, emaMid, emaVolume, emaTreble, quietTime;
    private double lastBeat = Double.NaN;
    private long beatCount;
    private int formation;
    private float slowFactor = 1f;
    private float speedBoostUntil, wideUntil, splitCooldownUntil;
    private float pierceUntil, chainUntil, shockwaveFlash;
    private float fastUntil, slowUntil, narrowUntil;
    /** 最近一次音频状态，供击球瞬间决定回击类型。 */
    private float lastBass, lastTreble, lastCentroid, lastConfidence;

    private final Ball[] balls = new Ball[MAX_BALLS];
    private final Brick[] bricks = new Brick[GlyphPattern.MAX_BRICKS];
    private final int[] glyphCols = new int[GlyphPattern.MAX_BRICKS];
    private final int[] glyphRows = new int[GlyphPattern.MAX_BRICKS];
    private GlyphPattern.Spec glyph;
    private int glyphCount;
    private boolean ghost;
    private long glyphRound;
    private final Shock[] shocks = new Shock[MAX_SHOCKS];
    private final Paddle paddle = new Paddle();
    private int shockCursor;
    private final float[] layout = new float[2];

    public BreakoutScene() {
        for (int i = 0; i < MAX_BALLS; i++) balls[i] = new Ball();
        for (int i = 0; i < bricks.length; i++) bricks[i] = new Brick();
        for (int i = 0; i < MAX_SHOCKS; i++) shocks[i] = new Shock();
        reset();
    }

    public Ball[] balls() { return balls; }
    public Brick[] bricks() { return bricks; }
    public Shock[] shocks() { return shocks; }
    public Paddle paddle() { return paddle; }
    public float aspect() { return aspect; }
    public float time() { return time; }
    public float colorT() { return colorT; }
    public float rescueFlash() { return rescueFlash; }
    public float shockwaveFlash() { return shockwaveFlash; }
    public boolean piercing() { return time < pierceUntil; }
    public boolean chaining() { return time < chainUntil; }
    public boolean fastActive() { return time < fastUntil; }
    public boolean slowActive() { return time < slowUntil; }
    public boolean narrowActive() { return time < narrowUntil; }
    public boolean wideActive() { return time < wideUntil; }
    public float bass() { return emaBass; }
    public float mid() { return emaMid; }
    public float treble() { return emaTreble; }
    public float volume() { return emaVolume; }
    public int formation() { return formation; }
    public long beatCount() { return beatCount; }

    /** 旋转屏幕会重置场景：坐标以宽为基准，比例变了必须重排。 */
    public void setAspect(float value) {
        float a = Math.max(.25f, Math.min(2f, value));
        if (Math.abs(a - aspect) < 1e-3f) return;
        aspect = a;
        reset();
    }

    public void setGlyph(GlyphPattern.Spec pattern) {
        readGlyph(pattern);
        glyphRound = 0;
        reset();
    }

    private void readGlyph(GlyphPattern.Spec pattern) {
        glyph = pattern;
        glyphCount = glyph == null ? 0 : glyph.gridCells(glyphCols, glyphRows);
    }

    public boolean ghostBricks() { return glyph != null && ghost; }

    public void reset() {
        ghost = true;
        restartAt = 0f;
        accumulator = time = colorT = rescueFlash = shockwaveFlash = 0f;
        emaBass = emaMid = emaVolume = emaTreble = quietTime = 0f;
        lastBeat = Double.NaN;
        beatCount = 0;
        slowFactor = 1f;
        speedBoostUntil = wideUntil = splitCooldownUntil = 0f;
        pierceUntil = chainUntil = 0f;
        fastUntil = slowUntil = narrowUntil = 0f;
        lastBass = lastTreble = lastCentroid = lastConfidence = 0f;
        paddle.x = .5f; paddle.v = 0f; paddle.width = paddle.targetWidth = .16f;
        paddle.shotType = SHOT_DRIVE; paddle.shotTimer = 0f; paddle.dash = 0f;
        for (Ball b : balls) { b.active = false; b.spin = 0f; }
        Ball b = balls[0];
        b.active = true;
        b.x = .5f; b.y = aspect * .74f;
        b.speedScale = 1f;
        float sp = BASE_SPEED;
        b.vx = sp * .42f;
        b.vy = -(float) Math.sqrt(sp * sp - b.vx * b.vx);
        for (int i = 0; i < TRAIL; i++) { b.trailX[i] = b.x; b.trailY[i] = b.y; }
        for (Shock s : shocks) s.active = false;
        for (Brick brick : bricks) { brick.x = 0f; brick.y = 0f; }
        if (glyph == null) rebuild(0);
        else placeGlyph();
    }

    /** 每帧调用：处理音频事件，然后以固定步长推进物理。 */
    public void update(float dt, Audio a) {
        dt = Math.max(0f, Math.min(.05f, dt));
        time += dt;
        float k = Math.min(1f, dt * 2f);
        emaBass += (a.bass - emaBass) * k;
        emaVolume += (a.volume - emaVolume) * k;
        emaMid += (a.mid - emaMid) * k;
        emaTreble += (a.treble - emaTreble) * k;
        colorT += (a.centroid - colorT) * Math.min(1f, dt * 5f);

        if (glyph != null) {
            // 全频平均值会被低能量 FFT bin 拉低，低频或中频有信号时也能点亮。
            float activity = Math.max(Math.max(emaVolume, emaTreble), Math.max(emaBass, emaMid));
            if (activity < .008f) ghost = true;
            else if (activity > .018f) ghost = false;
        }
        if (restartAt == 0f) handleAudio(a, dt);
        accumulator += dt;
        int guard = 0;
        while (accumulator >= STEP && guard++ < 8) {
            accumulator -= STEP;
            step(STEP);
        }
    }

    private void handleAudio(Audio a, float dt) {
        lastBass = emaBass;
        lastTreble = emaTreble;
        lastCentroid = colorT;
        lastConfidence = a.beatConfidence;
        float period = Math.max(.3f, a.periodMs / 1000f);
        if (!Double.isNaN(a.beatPosition)) {
            int now = (int) Math.floor(a.beatPosition);
            if (!Double.isNaN(lastBeat) && now > (int) Math.floor(lastBeat)) {
                beatCount++;
                if (a.beatConfidence > .5f) {
                    if (emaBass > .12f && a.bass - emaBass > .12f && a.flux > .6f) {
                        speedBoostUntil = time + 4f * period;
                    }
                    // 低频强拍：球进入穿透状态，连续碎砖不反弹。
                    if (emaBass > .10f && a.bass - emaBass > .08f && a.flux > .45f) {
                        pierceUntil = time + 3f * period;
                    }
                    if (glyph == null && beatCount % 16 == 0) rebuild((formation + 1) % FORMATIONS);
                }
            }
            lastBeat = a.beatPosition;
        }
        if (a.peak && emaTreble > .55f) {
            // 高频 peak：碎砖时波及相邻砖块，形成连锁爆破。
            chainUntil = time + 4f * period;
            if (time >= splitCooldownUntil) {
                split();
                splitCooldownUntil = time + 8f * period;
            }
        }
        quietTime = a.volume < .18f ? quietTime + dt : 0f;
        float targetSlow = quietTime > 2f ? .72f : 1f;
        slowFactor += (targetSlow - slowFactor) * Math.min(1f, dt * 3f);
        paddle.targetWidth = time < wideUntil ? .16f * 1.55f
                : (time < narrowUntil ? .16f * .60f : .16f);
    }

    private void split() {
        Ball source = null;
        for (Ball b : balls) if (b.active && (source == null || b.y > source.y)) source = b;
        if (source == null) return;
        int spawned = 0;
        for (Ball b : balls) {
            if (b.active || b == source) continue;
            b.active = true;
            b.x = source.x; b.y = source.y;
            b.speedScale = source.speedScale;
            b.spin = 0f;
            float angle = (spawned == 0 ? -.32f : .32f);
            b.vx = BASE_SPEED * (float) Math.sin(angle);
            b.vy = -(float) Math.sqrt(Math.max(.01f,
                    BASE_SPEED * BASE_SPEED - b.vx * b.vx));
            for (int i = 0; i < TRAIL; i++) { b.trailX[i] = b.x; b.trailY[i] = b.y; }
            if (++spawned >= 2) break;
        }
    }

    private void step(float h) {
        rescueFlash *= (float) Math.pow(.86, h * 60f);
        shockwaveFlash *= (float) Math.pow(.90, h * 60f);
        paddle.width += (paddle.targetWidth - paddle.width) * Math.min(1f, h * 8f);
        paddle.shotTimer = Math.max(0f, paddle.shotTimer - h);
        paddle.dash *= Math.max(0f, 1f - h * 2.5f);

        if (restartAt > 0f) {
            if (time >= restartAt) reset();
            return;
        }
        float speed = BASE_SPEED
                * (time < speedBoostUntil || time < fastUntil ? 1.22f : 1f)
                * (time < slowUntil ? .72f : 1f)
                * slowFactor;

        for (Ball b : balls) if (b.active) setSpeed(b, speed * b.speedScale);
        Ball track = threatBall();
        if (track != null) drivePaddle(track, h);

        float top = paddleTop();
        for (Ball b : balls) {
            if (!b.active) continue;
            float previousY = b.y;
            // 搓球侧旋作为额外横向速度，随飞行衰减；撞墙后反向并大幅减弱。
            b.x += (b.vx + b.spin) * h;
            b.y += b.vy * h;
            b.spin *= Math.max(0f, 1f - h * 2.2f);
            if (b.x < BALL_R) bounceAtSide(b, 1f);
            if (b.x > 1f - BALL_R) bounceAtSide(b, -1f);
            if (b.y < BALL_R) { b.y = BALL_R; b.vy = Math.abs(b.vy); }
            hitBricks(b);
            hitPaddle(b, top, previousY);
            if (b.vy > 0f && b.y - BALL_R > top) {
                b.active = false;
                if (activeBallCount() == 0) restartAt = time + RESTART_DELAY;
                continue;
            }
            for (int i = TRAIL - 1; i > 0; i--) {
                b.trailX[i] = b.trailX[i - 1];
                b.trailY[i] = b.trailY[i - 1];
            }
            b.trailX[0] = b.x; b.trailY[0] = b.y;
        }
        for (Shock s : shocks) {
            if (!s.active) continue;
            s.age += h;
            if (s.age > .42f) s.active = false;
        }
        int remaining = aliveBricks();
        if (remaining == 0 && restartAt == 0f) {
            for (Ball b : balls) b.active = false;
            balls[0].active = true;
            balls[0].x = .5f; balls[0].y = aspect * .74f;
            balls[0].vx = BASE_SPEED * .42f;
            balls[0].vy = -(float) Math.sqrt(BASE_SPEED * BASE_SPEED - balls[0].vx * balls[0].vx);
            balls[0].speedScale = 1f;
            balls[0].spin = 0f;
            for (int i = 0; i < TRAIL; i++) {
                balls[0].trailX[i] = balls[0].x;
                balls[0].trailY[i] = balls[0].y;
            }
            if (glyph == null) rebuild((formation + 1) % FORMATIONS);
            else {
                readGlyph(GlyphPattern.nextRound(glyph, ++glyphRound));
                placeGlyph();
            }
        }
    }

    /**
     * 优先接最早能赶上的下降球。来不及接时，继续寻找下一颗可接的球。
     */
    public Ball threatBall() {
        Ball best = null;
        Ball fallback = null;
        float bestEta = Float.POSITIVE_INFINITY;
        float fallbackEta = Float.POSITIVE_INFINITY;
        for (Ball b : balls) {
            if (!b.active || b.y > paddleTop()) continue;
            float eta = landingTime(b);
            if (fallback == null || eta < fallbackEta) {
                fallback = b;
                fallbackEta = eta;
            }
            if (eta >= bestEta) continue;
            float gap = Math.max(0f, Math.abs(predictLanding(b) - paddle.x) - paddle.width * .5f);
            if (gap <= PADDLE_MAX_SPEED * eta + BALL_R) {
                bestEta = eta;
                best = b;
            }
        }
        return best != null ? best : fallback;
    }

    private float landingTime(Ball ball) {
        return ball.vy > 1e-5f
                ? Math.max(0f, (paddleTop() - BALL_R - ball.y) / ball.vy)
                : Float.POSITIVE_INFINITY;
    }

    private int activeBallCount() {
        int count = 0;
        for (Ball b : balls) if (b.active) count++;
        return count;
    }

    private void drivePaddle(Ball b, float h) {
        float top = paddleTop();
        float t = b.vy > 1e-5f ? (top - BALL_R - b.y) / b.vy : 0f;
        float target = t > 0f ? predictLanding(b) : b.x;
        float half = paddle.width * .5f;

        boolean lastBall = activeBallCount() == 1;
        boolean falling = b.vy > 1e-5f;
        if (!falling) {
            // 球上升时先等在顶部反弹后可能落下的区域。
            float flight = (b.y - BALL_R + top - 2f * BALL_R) / Math.max(.08f, -b.vy);
            target = predictFlightX(b, flight);
        } else if (lastBall && Math.abs(target - paddle.x) < half * .82f) {
            // 想改变反弹方向，必须先移动挡板，使预测落点落在相应一侧。
            float limit = shotLimit(chooseShot());
            Brick brick = chooseBrick(target, top - BALL_R, limit * .82f);
            if (brick != null) {
                float angle = (float) Math.atan2(brick.x - target, top - BALL_R - brick.y);
                float offset = clamp(angle / limit, -.82f, .82f);
                target -= half * offset;
            }
        } else if (!lastBall) {
            // 落点接近且到达时间相近时，尽量用同一块挡板覆盖两颗球。
            float minCenter = target - half * .85f;
            float maxCenter = target + half * .85f;
            for (Ball other : balls) {
                if (!other.active || other == b || other.y > top) continue;
                float otherEta = landingTime(other);
                if (Math.abs(otherEta - t) > .12f) continue;
                float otherX = predictLanding(other);
                float low = Math.max(minCenter, otherX - half * .85f);
                float high = Math.min(maxCenter, otherX + half * .85f);
                if (low <= high) {
                    minCenter = low;
                    maxCenter = high;
                }
            }
            target = (minCenter + maxCenter) * .5f;
        }
        target = clamp(target, half, 1f - half);

        float gap = Math.abs(target - paddle.x);
        float eta = landingTime(b);
        boolean urgent = falling && eta < .38f && gap > half * .4f;
        if (urgent) paddle.dash = Math.min(1f, paddle.dash + h * 6f);
        float maxSpeed = falling ? PADDLE_MAX_SPEED : 1.25f;
        float settleTime = clamp(eta * .40f, .055f, .22f);
        float desiredVelocity = clamp((target - paddle.x) / settleTime, -maxSpeed, maxSpeed);
        float accel = clamp((desiredVelocity - paddle.v) * 22f, -18f, 18f);
        paddle.v = clamp(paddle.v + accel * h, -maxSpeed, maxSpeed);
        paddle.x = clamp(paddle.x + paddle.v * h, half, 1f - half);
    }

    /** 把两侧墙展开，解析求球到达挡板线时的 x；周期为 2（x 域 [0,1] 来回反射）。 */
    public float predict(float unwrappedX) {
        float p = unwrappedX - 2f * (float) Math.floor(unwrappedX / 2f);
        return p <= 1f ? p : 2f - p;
    }

    /** 供测试直接验证落点预测。 */
    public float predictLanding(Ball b) {
        float top = paddleTop();
        if (b.vy <= 1e-5f) return b.x;
        float t = (top - BALL_R - b.y) / b.vy;
        return t <= 0f ? b.x : predictFlightX(b, t);
    }

    private float predictFlightX(Ball b, float t) {
        float drift = b.spin * (1f - (float) Math.exp(-2.2f * t)) / 2.2f;
        float span = 1f - 2f * BALL_R;
        return BALL_R + span * predict((b.x + b.vx * t + drift - BALL_R) / span);
    }

    private void hitPaddle(Ball b, float top, float previousY) {
        if (b.vy <= 0f || b.y + BALL_R < top || previousY > top) return;
        float half = paddle.width * .5f;
        if (Math.abs(b.x - paddle.x) > half + BALL_R) return;
        float offset = clamp((b.x - paddle.x) / half, -1f, 1f);
        applyShot(b, chooseShot(), offset);
        b.y = top - BALL_R;
    }

    /**
     * 回击类型由音乐决定：低频主导偏削球，高频或频谱质心高偏搓球；
     * 挡板正处于扑救冲刺状态时强制为救球。
     */
    private int chooseShot() {
        if (paddle.dash > .45f) return SHOT_SAVE;
        float bias = lastBass - lastTreble;
        if (bias > .06f && lastConfidence > .25f) return SHOT_CHOP;
        if (-bias > .08f || lastCentroid > .58f) return SHOT_SPIN;
        return SHOT_DRIVE;
    }

    private static float shotLimit(int shot) {
        return shot == SHOT_SAVE ? 1.10f : shot == SHOT_CHOP ? .95f : 1.05f;
    }

    private int aliveBricks() {
        int n = 0;
        for (Brick brick : bricks) if (brick.alive) n++;
        return n;
    }

    /** 横向密度仅提供清场加分，瞄准点始终取剩余砖的实际坐标。 */
    private final int[] columnDensity = new int[COLS];

    Brick chooseBrick(float fromX, float fromY, float angleLimit) {
        java.util.Arrays.fill(columnDensity, 0);
        int remaining = 0, activeBalls = 0;
        for (Ball ball : balls) if (ball.active) activeBalls++;
        for (Brick brick : bricks) {
            if (!brick.alive || brick.y >= fromY) continue;
            columnDensity[columnBin(brick.x)]++;
            remaining++;
        }
        boolean clearing = remaining <= 5;
        boolean combo = piercing() || chaining();
        float maxSlope = (float) Math.tan(angleLimit);
        Brick best = null;
        boolean bestReachable = false;
        float bestScore = Float.NEGATIVE_INFINITY;
        for (Brick brick : bricks) {
            if (!brick.alive || brick.y >= fromY) continue;
            int bin = columnBin(brick.x);
            int nearby = columnDensity[bin] - 1
                    + (bin > 0 ? columnDensity[bin - 1] : 0)
                    + (bin + 1 < COLS ? columnDensity[bin + 1] : 0);
            float dx = Math.abs(brick.x - fromX), dy = fromY - brick.y;
            float miss = Math.max(0f, dx - dy * maxSlope - brick.w * .5f - BALL_R);
            boolean reachable = miss == 0f;
            float density = clearing ? 0f : nearby * (combo ? .48f : .20f);
            float bonus = clearing ? 0f : itemValue(brick.type, activeBalls);
            float score = 1f + density + bonus - dx * .75f - dy * .40f - miss * 6f;
            if ((reachable && !bestReachable) || (reachable == bestReachable && score > bestScore)) {
                bestScore = score;
                bestReachable = reachable;
                best = brick;
            }
        }
        return best;
    }

    private static int columnBin(float x) {
        return Math.max(0, Math.min(COLS - 1, (int) (x * COLS)));
    }

    private float itemValue(int type, int activeBalls) {
        switch (type) {
            case ITEM_MULTI:
                return Math.min(2, MAX_BALLS - activeBalls) * .95f;
            case ITEM_WIDE:
                return !wideActive() ? 1.35f : wideUntil - time < 2f ? .55f : .15f;
            case ITEM_FAST:
                return fastActive() ? .15f : paddle.dash > .30f ? .10f : .85f;
            case ITEM_SLOW:
                return slowActive() ? .05f : activeBalls > 1 || paddle.dash > .30f ? .70f : -.20f;
            case ITEM_NARROW:
                return -.70f;
            default:
                return 0f;
        }
    }

    private void applyShot(Ball b, int shot, float offset) {
        paddle.shotType = shot;
        paddle.shotTimer = .65f;
        if (shot == SHOT_SAVE) {
            paddle.dash = 1f;
            rescueFlash = Math.max(rescueFlash, .80f);
        }
        float sp = (float) Math.sqrt(b.vx * b.vx + b.vy * b.vy);
        if (sp < 1e-5f) sp = BASE_SPEED;
        if (shot == SHOT_CHOP) b.speedScale = Math.max(.66f, b.speedScale * .76f);
        else if (shot == SHOT_SAVE) b.speedScale = Math.min(1.38f, b.speedScale * 1.14f);

        float angle = offset * shotLimit(shot);
        b.spin = shot == SHOT_SPIN ? offset * .14f : 0f;
        b.vx = sp * (float) Math.sin(angle);
        b.vy = -sp * (float) Math.cos(angle);
    }

    private void bounceAtSide(Ball b, float inward) {
        b.x = inward > 0f ? BALL_R : 1f - BALL_R;
        b.vx = inward * Math.abs(b.vx);
        b.spin = inward * Math.abs(b.spin) * .5f;
    }

    private void setSpeed(Ball b, float speed) {
        float m = (float) Math.sqrt(b.vx * b.vx + b.vy * b.vy);
        if (m < 1e-5f) { b.vx = 0f; b.vy = -speed; return; }
        float k = speed / m;
        b.vx *= k; b.vy *= k;
    }

    private void hitBricks(Ball b) {
        if (ghostBricks()) return;
        boolean pierce = time < pierceUntil;
        int broken = 0;
        for (Brick brick : bricks) {
            if (!brick.alive) continue;
            float nx = clamp(b.x, brick.x - brick.w * .5f, brick.x + brick.w * .5f);
            float ny = clamp(b.y, brick.y - brick.h * .5f, brick.y + brick.h * .5f);
            float dx = b.x - nx, dy = b.y - ny;
            if (dx * dx + dy * dy > BALL_R * BALL_R) continue;
            destroyBrick(b, brick, pierce, dx, dy);
            // 穿透时一步最多碎 3 块，避免瞬间清空整面墙。
            if (!pierce || ++broken >= 3) break;
        }
    }

    private void destroyBrick(Ball b, Brick brick, boolean pierce, float dx, float dy) {
        brick.alive = false;
        if (!pierce) {
            // 球与砖角接触时按接触法线反射，平面接触则只翻转法线分量。
            float lengthSquared = dx * dx + dy * dy;
            if (lengthSquared > 1e-10f) {
                float approach = b.vx * dx + b.vy * dy;
                if (approach < 0f) {
                    float impulse = 2f * approach / lengthSquared;
                    b.vx -= impulse * dx;
                    b.vy -= impulse * dy;
                }
            } else {
                b.vy = -b.vy;
            }
        }
        applyItem(brick.type);
        spawnShock(brick.x, brick.y, 1f);
        if (time < chainUntil) {
            for (Brick other : bricks) {
                if (!other.alive) continue;
                if (Math.abs(other.col - brick.col) <= 1
                        && Math.abs(other.row - brick.row) <= 1) {
                    other.alive = false;
                    spawnShock(other.x, other.y, .7f);
                }
            }
        }
    }

    /** 道具砖被击碎时立即生效；限时类道具用绝对时间记录，到点自动失效。 */
    private void applyItem(int type) {
        switch (type) {
            case ITEM_SLOW:
                slowUntil = time + 6f;
                break;
            case ITEM_FAST:
                fastUntil = time + 6f;
                break;
            case ITEM_WIDE:
                wideUntil = time + 8f;
                break;
            case ITEM_NARROW:
                narrowUntil = time + 5f;
                break;
            case ITEM_MULTI:
                split();
                break;
            default:
                break;
        }
    }

    private void spawnShock(float x, float y, float scale) {
        Shock s = shocks[shockCursor];
        shockCursor = (shockCursor + 1) % MAX_SHOCKS;
        s.active = true; s.x = x; s.y = y; s.age = 0f; s.scale = scale;
    }

    private float paddleTop() { return aspect - PADDLE_MARGIN; }

    private void placeGlyph() {
        float top = aspect * BRICK_TOP;
        float bottom = Math.min(aspect * .68f, aspect * .74f - BALL_R);
        float rowPitch = (bottom - top) / glyph.gridRows;
        float colPitch = Math.min(.90f / glyph.gridCols, rowPitch * 1.55f);
        float gap = 1.5f * BALL_R;
        for (int i = 0; i < bricks.length; i++) {
            Brick brick = bricks[i];
            brick.alive = i < glyphCount;
            if (!brick.alive) continue;
            int col = glyphCols[i], row = glyphRows[i];
            brick.col = col;
            brick.row = row;
            brick.band = row * 3 / glyph.gridRows;
            brick.type = brickType((int) Math.floorMod(glyph.seed + col * 7L + row * 13L, 23L));
            brick.x = brick.targetX = .5f + (col + .5f - glyph.gridCols * .5f) * colPitch;
            brick.y = brick.targetY = top + (row + .5f) * rowPitch;
            brick.w = colPitch - gap;
            brick.h = rowPitch - gap;
        }
    }

    private static int brickType(int hash) {
        if (hash == 0) return ITEM_MULTI;
        if (hash <= 2) return ITEM_FAST;
        if (hash <= 4) return ITEM_SLOW;
        if (hash == 5) return ITEM_WIDE;
        if (hash == 6) return ITEM_NARROW;
        return ITEM_NONE;
    }

    private void rebuild(int next) {
        for (int i = BRICK_COUNT; i < bricks.length; i++) bricks[i].alive = false;
        formation = next;
        for (int row = 0; row < ROWS; row++) {
            for (int col = 0; col < COLS; col++) {
                Brick b = bricks[row * COLS + col];
                b.col = col; b.row = row;
                b.band = row < ROWS / 3 ? 0 : (row < 2 * ROWS / 3 ? 1 : 2);
                int h = (col * 7 + row * 13 + formation * 5) % 23;
                b.type = brickType(h);
                b.alive = mask(formation, col, row);
                b.w = (.9f / COLS) * .88f;
                b.h = (aspect * BRICK_SPAN / ROWS) * .72f;
                layout(formation, col, row, layout);
                // 环阵把每行排成同心圆，半径越小的圈周长越短；
                // 砖宽必须按各自周长算，否则内圈 10 块砖会互相叠压。
                if (formation == F_RING) {
                    float v0 = (row + .5f) / ROWS;
                    float radiusX = .10f + v0 * .32f;
                    float arc = (float) (Math.PI * 2) * radiusX / COLS;
                    b.w = Math.min(b.w, arc * .80f);
                    b.h = Math.min(b.h, aspect * .10f * .70f);
                }
                b.targetX = layout[0]; b.targetY = layout[1];
                if (b.x == 0f && b.y == 0f) { b.x = b.targetX; b.y = b.targetY; }
            }
        }
        // 阵型切换后砖块不是瞬移：渲染器每帧把 x/y 弹向 target。
    }

    /** 渲染器每帧调用：砖块目标位置的弹簧插值。 */
    public void easeBricks(float dt) {
        float k = Math.min(1f, dt * 6f);
        for (Brick b : bricks) {
            b.x += (b.targetX - b.x) * k;
            b.y += (b.targetY - b.y) * k;
        }
    }

    /** 供测试把场景切到指定阵型（走真实的 rebuild，尺寸与位置都是生产逻辑）。 */
    void forceFormation(int f) { rebuild(f); }

    /** 供测试验证阵型掩码，不改动仿真状态。 */
    public static boolean formationMask(int f, int col, int row) {
        return mask(f, col, row);
    }

    private static boolean mask(int f, int col, int row) {
        float u = (col + .5f) / COLS;
        float v = (row + .5f) / ROWS;
        switch (f) {
            case F_DIAMOND:
                return Math.abs(u - .5f) / .5f + Math.abs(v - .5f) / .5f <= 1.05f;
            case F_ARCH: {
                float edge = Math.abs(u - .5f) * 2f;
                return v >= .15f + .45f * edge * edge;
            }
            case F_WAVE:
                return Math.abs(v - (.5f + .22f * (float) Math.sin(u * Math.PI * 3f))) <= .18f;
            default:
                return true;
        }
    }

    private void layout(int f, int col, int row, float[] out) {
        float u = (col + .5f) / COLS;
        float v = (row + .5f) / ROWS;
        float x = .05f + u * .9f;
        float y = aspect * (BRICK_TOP + v * BRICK_SPAN);
        switch (f) {
            case F_DIAMOND: {
                float taper = .55f + .45f * (1f - Math.abs(v - .5f) * 2f);
                x = .5f + (x - .5f) * taper;
                break;
            }
            case F_ARCH: {
                float nx = (x - .5f) * 2f;
                y -= aspect * .10f * (1f - nx * nx);
                break;
            }
            case F_WAVE:
                y += aspect * .045f * (float) Math.sin(u * Math.PI * 3f);
                break;
            case F_RING: {
                float angle = u * (float) (Math.PI * 2);
                float radiusY = aspect * (.10f + v * .13f);
                float radiusX = .10f + v * .32f;
                x = .5f + (float) Math.cos(angle) * radiusX;
                y = aspect * .28f + (float) Math.sin(angle) * radiusY;
                break;
            }
            default:
                break;
        }
        out[0] = clamp(x, .02f, .98f);
        out[1] = clamp(y, aspect * (BRICK_TOP - .01f), aspect * (BRICK_TOP + BRICK_SPAN + .02f));
    }

    private static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}
