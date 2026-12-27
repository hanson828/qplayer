package dev.t1m3.qplayer.lyric.tempera;

import java.util.List;

// src/components/visualizer/tempera/temperaTransitions.ts
// 段落（paragraph）边界的 seek 稳定过渡帧。镜头（shot）边界不需要过渡：在运行时各构图会直接
// 交接给彼此。这里的每一种过渡都由大块图形或镜头主导，并沿镜头的流向角运动，因此出/入段落沿
// 同一方向行进，整段边界读起来像是一次连续的运动。

public final class TemperaTransitions {

    /** 段落过渡帧：描述某一时刻出/入构图叠加在静止帧之上的偏移与效果。 */
    public static class TemperaTransitionFrame {
        public float x;
        public float y;
        public float scale;
        public float rotation;
        public float alpha;
        public float blur;
        /** 运行时覆盖层绘制的擦除块的 0..2 扫过行程；1 表示完整覆盖。 */
        public float wipe;
        /** 擦除块扫过的方向，弧度；与镜头流向一致。 */
        public float wipeAngle;

        public TemperaTransitionFrame() {}

        public TemperaTransitionFrame(float x, float y, float scale, float rotation,
                                      float alpha, float blur, float wipe, float wipeAngle) {
            this.x = x;
            this.y = y;
            this.scale = scale;
            this.rotation = rotation;
            this.alpha = alpha;
            this.blur = blur;
            this.wipe = wipe;
            this.wipeAngle = wipeAngle;
        }
        public void resetToIdle() {
            this.x = 0f;
            this.y = 0f;
            this.scale = 1f;
            this.rotation = 0f;
            this.alpha = 1f;
            this.blur = 0f;
            this.wipe = 0f;
            this.wipeAngle = 0f;
        }
    }

    /** 静止（无过渡）帧：构图原样停在画面里。 */
    public static final TemperaTransitionFrame IDLE_TEMPERA_TRANSITION_FRAME =
            new TemperaTransitionFrame(0f, 0f, 1f, 0f, 1f, 0f, 0f, 0f);

    /** 返回一帧与静止帧等值的全新副本，供各分支覆盖字段，避免改动共享的静止常量。 */
    private static TemperaTransitionFrame idleCopy() {
        return new TemperaTransitionFrame(0f, 0f, 1f, 0f, 1f, 0f, 0f, 0f);
    }

    /**
     * 解析边界的一侧。exit 让出构图沿流向继续前行；enter 让入构图从上游出发并沿同一向量抵达，
     * 因此整段交换过程中屏幕上的运动方向从不改变。
     */
    public static TemperaTransitionFrame resolveTemperaTransitionEffectFrame(
            String kind, String phase, double progress, float flowAngle) {
        return resolveTemperaTransitionEffectFrameInto(kind, phase, progress, flowAngle, idleCopy());
    }

    public static TemperaTransitionFrame resolveTemperaTransitionEffectFrameInto(
            String kind, String phase, double progress, float flowAngle, TemperaTransitionFrame out) {
        out.resetToIdle();
        float linear = TemperaMotionEasing.clamp01(progress);
        float eased = TemperaMotionEasing.easeInOut(linear);
        float flowX = (float) Math.cos(flowAngle);
        float flowY = (float) Math.sin(flowAngle);
        boolean exit = "exit".equals(phase);

        if ("block-wipe".equals(kind)) {
            out.wipe = exit ? eased : 1f + eased;
            out.wipeAngle = flowAngle;
            return out;
        }

        if ("camera-pan".equals(kind)) {
            float travel = 0.5f;
            float offset = exit ? eased * travel : -(1f - eased) * travel;
            float alpha = exit
                    ? 1f - TemperaMotionEasing.clamp01((linear - 0.72f) / 0.28f)
                    : TemperaMotionEasing.clamp01(linear / 0.3f);
            out.x = flowX * offset;
            out.y = flowY * offset;
            out.scale = 1f + (exit ? eased : 1f - eased) * 0.03f;
            out.alpha = alpha;
            out.wipeAngle = flowAngle;
            return out;
        }

        float drift = (exit ? eased : eased - 1f) * 0.09f;
        float away = exit ? eased : 1f - eased;
        out.x = flowX * drift;
        out.y = flowY * drift;
        out.scale = 1f + away * 0.07f;
        out.alpha = exit
                ? 1f - TemperaMotionEasing.clamp01((linear - 0.55f) / 0.45f)
                : TemperaMotionEasing.clamp01(linear / 0.45f);
        out.blur = away * 6f;
        out.wipeAngle = flowAngle;
        return out;
    }

    public static TemperaTransitionFrame resolveTemperaExitTransitionFrame(
            TemperaTypes.Paragraph paragraph, double time, boolean enabled) {
        return resolveTemperaExitTransitionFrameInto(paragraph, time, enabled, null);
    }

    public static TemperaTransitionFrame resolveTemperaExitTransitionFrameInto(
            TemperaTypes.Paragraph paragraph, double time, boolean enabled, TemperaTransitionFrame out) {
        TemperaTypes.Transition transition = paragraph.transitionOut;
        if (!enabled || transition == null || time < transition.startTime) {
            return IDLE_TEMPERA_TRANSITION_FRAME;
        }
        double progress = (time - transition.startTime)
                / Math.max(transition.endTime - transition.startTime, 0.001);
        List<TemperaTypes.Shot> shots = paragraph.shots;
        float flowAngle = 0f;
        if (shots != null && !shots.isEmpty()) {
            flowAngle = shots.get(shots.size() - 1).flowAngle;
        }
        return resolveTemperaTransitionEffectFrameInto(
                transition.kind, "exit", progress, flowAngle, out != null ? out : idleCopy());
    }

    public static TemperaTransitionFrame resolveTemperaEnterTransitionFrame(
            String kind, double timeSinceStart, double duration, boolean enabled, float flowAngle) {
        return resolveTemperaEnterTransitionFrameInto(kind, timeSinceStart, duration, enabled, flowAngle, null);
    }

    public static TemperaTransitionFrame resolveTemperaEnterTransitionFrameInto(
            String kind, double timeSinceStart, double duration, boolean enabled, float flowAngle,
            TemperaTransitionFrame out) {
        if (!enabled || kind == null || timeSinceStart < 0 || timeSinceStart > duration) {
            return IDLE_TEMPERA_TRANSITION_FRAME;
        }
        return resolveTemperaTransitionEffectFrameInto(
                kind, "enter", timeSinceStart / Math.max(duration, 0.001), flowAngle,
                out != null ? out : idleCopy());
    }

    private TemperaTransitions() {}
}
