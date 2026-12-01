package com.baidu.carplayer.visualizer.breakout;

/** 固定字库生成的曲目阵型。栅格化写入调用方的预分配缓冲。 */
public final class GlyphPattern {
    public static final int MAX_BRICKS = 60;
    public static final int MAX_CHARS = 3;
    public static final int TEMPLATE_S = 0, TEMPLATE_D = 1, TEMPLATE_T = 2;
    private static final int GAP = 2;

    public static final class Spec {
        private final int[] keys;
        public final int count, template, brickCount, gridCols, gridRows;
        public final long seed;

        private Spec(int[] keys, int template, long seed, int brickCount) {
            this.keys = keys;
            this.count = keys.length;
            this.template = template;
            this.seed = seed;
            this.brickCount = brickCount;
            gridCols = count * GlyphFont.BIG_COLS + (count - 1) * GAP;
            gridRows = GlyphFont.BIG_ROWS;
        }

        public int charKey(int index) { return keys[index]; }

        public int gridCells(int[] cols, int[] rows) {
            int n = 0;
            for (int i = 0; i < count; i++) {
                int base = i * (GlyphFont.BIG_COLS + GAP);
                for (int row = 0; row < gridRows; row++) {
                    for (int col = 0; col < GlyphFont.BIG_COLS; col++) {
                        if (!GlyphFont.cell57(keys[i], row, col)) continue;
                        cols[n] = base + col;
                        rows[n++] = row;
                    }
                }
            }
            return n;
        }
    }

    private GlyphPattern() { }

    public static long stableHash(String value) {
        long hash = 0xcbf29ce484222325L;
        for (int i = 0; i < value.length(); i++) {
            hash ^= value.charAt(i);
            hash *= 0x100000001b3L;
        }
        return hash;
    }

    public static Spec generate(long seed, int bpm, int key, int titleKey) {
        int template = (int) Math.floorMod(seed, 3L);
        int fallback = (int) Math.floorMod(seed >>> 8, GlyphFont.SIZE);
        int tonic = key >= 10 && key <= GlyphFont.indexOf('G') ? key : fallback;
        int marker = titleKey >= 0 && titleKey < GlyphFont.SIZE ? titleKey : fallback;
        boolean knownBpm = bpm >= 60 && bpm <= 220;
        int tens = knownBpm ? bpm / 10 % 10 : marker;
        int ones = knownBpm ? bpm % 10 : marker;
        int single = key >= 10 && key <= GlyphFont.indexOf('G') ? tonic : knownBpm ? tens : fallback;
        if (template == TEMPLATE_T) {
            Spec triple = fit(seed, TEMPLATE_T, tonic, tens, ones);
            if (knownBpm && triple != null) return triple;
        }
        if (template != TEMPLATE_S) {
            Spec pair = fit(seed, TEMPLATE_D, knownBpm ? ones : marker, tonic);
            if (pair != null) return pair;
        }
        return fit(seed, TEMPLATE_S, single);
    }

    /** 每次清屏重新抽取整组字形，曲目和轮次相同则可重现。 */
    static Spec nextRound(Spec current, long round) {
        java.util.Random random = new java.util.Random(current.seed ^ (round * 0x9E3779B97F4A7C15L));
        int[] keys = new int[current.count];
        for (int attempt = 0; attempt < 32; attempt++) {
            for (int i = 0; i < keys.length; i++) keys[i] = random.nextInt(GlyphFont.SIZE);
            if (java.util.Arrays.equals(keys, current.keys)) continue;
            Spec candidate = fit(current.seed, current.template, keys);
            if (candidate != null) return candidate;
        }
        // 极端情况下优先保持原模板，从随机起点找能容纳的替换字形。
        System.arraycopy(current.keys, 0, keys, 0, keys.length);
        int slot = random.nextInt(keys.length);
        int start = random.nextInt(GlyphFont.SIZE);
        for (int i = 0; i < GlyphFont.SIZE; i++) {
            keys[slot] = (start + i) % GlyphFont.SIZE;
            if (keys[slot] == current.keys[slot]) continue;
            Spec candidate = fit(current.seed, current.template, keys);
            if (candidate != null) return candidate;
        }
        return current;
    }

    private static Spec fit(long seed, int template, int... keys) {
        int bricks = 0;
        for (int key : keys) bricks += GlyphFont.litCount57(key);
        return bricks <= MAX_BRICKS ? new Spec(keys, template, seed, bricks) : null;
    }
}
