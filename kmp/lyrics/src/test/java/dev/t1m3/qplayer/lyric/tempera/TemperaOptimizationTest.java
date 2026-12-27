package dev.t1m3.qplayer.lyric.tempera;

import org.jetbrains.skia.Surface;
import org.junit.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.*;

/** Targeted regression tests for Tempera math, caching, and batched geometry optimizations. */
public final class TemperaOptimizationTest {

    @Test
    public void easingLutMatchesExactCubicBezierAndSoftBackPolynomial() {
        assertEquals(0f, TemperaMotionEasing.easeEnter(-0.5), 0f);
        assertEquals(0f, TemperaMotionEasing.easeEnter(0.0), 0f);
        assertEquals(1f, TemperaMotionEasing.easeEnter(1.0), 0f);
        assertEquals(1f, TemperaMotionEasing.easeEnter(1.5), 0f);
        assertEquals(0f, TemperaMotionEasing.easeInOut(-0.5), 0f);
        assertEquals(0f, TemperaMotionEasing.easeInOut(0.0), 0f);
        assertEquals(1f, TemperaMotionEasing.easeInOut(1.0), 0f);
        assertEquals(1f, TemperaMotionEasing.easeInOut(1.5), 0f);

        for (int i = 0; i <= 1000; i++) {
            double t = i / 1000.0;
            float exactEnter = exactCubicBezier(0.22, 1, 0.36, 1, t);
            float exactInOut = exactCubicBezier(0.62, 0, 0.32, 1, t);
            assertEquals("easeEnter LUT accuracy at t=" + t,
                    exactEnter, TemperaMotionEasing.easeEnter(t), 1e-4f);
            assertEquals("easeInOut LUT accuracy at t=" + t,
                    exactInOut, TemperaMotionEasing.easeInOut(t), 1e-4f);
            double expectedBack = 1.0 + 2.42 * Math.pow(t - 1.0, 3) + 1.42 * Math.pow(t - 1.0, 2);
            assertEquals("easeSoftBack polynomial at t=" + t,
                    (float) expectedBack, TemperaMotionEasing.easeSoftBack(t), 1e-5f);
        }
    }

    private static float exactCubicBezier(double x1, double y1, double x2, double y2, double target) {
        if (target <= 0.0) return 0f;
        if (target >= 1.0) return 1f;
        double low = 0.0;
        double high = 1.0;
        for (int i = 0; i < 40; i++) {
            double mid = (low + high) * 0.5;
            double inv = 1.0 - mid;
            double x = 3 * inv * inv * mid * x1 + 3 * inv * mid * mid * x2 + mid * mid * mid;
            if (x < target) low = mid;
            else high = mid;
        }
        double s = (low + high) * 0.5;
        double inv = 1.0 - s;
        return (float) (3 * inv * inv * s * y1 + 3 * inv * s * s * y2 + s * s * s);
    }

    @Test
    public void temperaMotionEarlyOutAndSettledStatesAreExact() {
        TemperaMotion.Input input = new TemperaMotion.Input();
        input.startTime = 2.0;
        input.settleTime = 2.6;
        input.endTime = 2.5;
        input.releaseTime = 4.0;
        input.enterX = 40f;
        input.enterY = -20f;
        input.enterScale = 0.7f;
        input.rotation = 0.1f;
        input.enterStyle = "slide";
        input.trackingX = 10f;
        input.trackingY = -5f;

        TemperaMotion.Frame pre = TemperaMotion.resolve(input, 1.5, 1f);
        assertFalse(pre.visible);
        assertEquals(0f, pre.alpha, 0f);
        assertEquals(0f, pre.echoAlpha, 0f);

        TemperaMotion.Frame active = TemperaMotion.resolve(input, 2.2, 1f);
        assertTrue(active.visible);
        assertTrue(active.alpha > 0f);

        TemperaMotion.Frame settled = TemperaMotion.resolve(input, 4.5, 1f);
        assertTrue(settled.visible);
        assertEquals(1f, settled.alpha, 1e-6f);
        assertEquals(0f, settled.echoAlpha, 1e-6f);
        assertEquals(1f, settled.scaleX, 1e-6f);
        assertEquals(1f, settled.scaleY, 1e-6f);
        assertEquals(10f * 0.055f, settled.x, 1e-5f);
        assertEquals(-5f * 0.055f, settled.y, 1e-5f);
    }

    @Test
    public void temperaCameraZeroAllocOverloadsMatchAllocatingOverloads() {
        TemperaTypes.CameraKey start = new TemperaTypes.CameraKey(-0.05f, 0.03f, 0.96f, -0.02f);
        TemperaTypes.CameraKey end = new TemperaTypes.CameraKey(0.06f, -0.04f, 1.08f, 0.02f);
        TemperaCamera.Key kStart = new TemperaCamera.Key(start.x, start.y, start.zoom, start.rotation);
        TemperaCamera.Key kEnd = new TemperaCamera.Key(end.x, end.y, end.zoom, end.rotation);
        TemperaCamera.Frame scratch = new TemperaCamera.Frame();
        for (float p : new float[]{0f, 0.25f, 0.5f, 0.85f, 1f, 1.25f}) {
            TemperaCamera.Frame expected = TemperaCamera.resolve(kStart, kEnd, p);
            TemperaCamera.resolve(start, end, p, scratch);
            assertEquals(expected.x, scratch.x, 1e-6f);
            assertEquals(expected.y, scratch.y, 1e-6f);
            assertEquals(expected.scale, scratch.scale, 1e-6f);
            assertEquals(expected.rotation, scratch.rotation, 1e-6f);
        }
        TemperaCamera.Frame expectedBreath = TemperaCamera.breath(3.7f, 1.2f);
        TemperaCamera.breath(3.7f, 1.2f, scratch);
        assertEquals(expectedBreath.x, scratch.x, 1e-6f);
        assertEquals(expectedBreath.y, scratch.y, 1e-6f);
        assertEquals(expectedBreath.scale, scratch.scale, 1e-6f);
        assertEquals(expectedBreath.rotation, scratch.rotation, 1e-6f);
    }

    @Test
    public void temperaBoxesPolylinesAndNestedGraphicSubtreePaintAndCloseCleanly() {
        List<float[]> rects = Arrays.asList(
                new float[]{10f, 10f, 8f, 8f},
                new float[]{30f, 10f, 8f, 8f},
                new float[]{50f, 30f, 12f, 12f});
        List<float[]> lines = Arrays.asList(
                new float[]{5f, 5f, 40f, 20f, 70f, 10f},
                new float[]{10f, 50f, 60f, 60f});
        TemperaDraw.Graphic root = new TemperaDraw.Graphic();
        root.setPosition(12f, 8f).alpha = 0.8f;
        root.add(new TemperaDraw.Boxes(rects, "#ff3366", 1f));
        TemperaDraw.Graphic child = new TemperaDraw.Graphic();
        child.setPosition(4f, 6f).alpha = 0.5f;
        child.add(new TemperaDraw.Polylines(lines, "#2288ff", 1f, 2f));
        root.addGraphic(child);

        try (Surface surface = Surface.Companion.makeRasterN32Premul(128, 128);
             SkiaTemperaGraphics graphics = new SkiaTemperaGraphics()) {
            graphics.bind(surface.getCanvas());
            root.paint(graphics);
            // Direct child paint with non-null parent must also honor parent transform & alpha cleanly
            child.paint(graphics);
            // Exercise cached unit radial shader multiple times with changing center/radius
            int[] colors = {0xFF_FF0000, 0x00_FF0000};
            float[] stops = {0f, 1f};
            graphics.drawRadial(128, 128, 30, 30, 40, colors, stops, 0.5f);
            graphics.drawRadial(128, 128, 60, 70, 55, colors, stops, 0.5f);
            // Exercise ShapedLine TextBlob path in SkiaTemperaGraphics
            TemperaGraphics.Text shaped = graphics.shape(700, 28f, "Hello 凝彩");
            if (shaped != null) {
                try {
                    assertTrue(shaped.width() > 0f);
                    graphics.drawText(shaped, 10f, 40f, 0xFFFFFFFF, 1f);
                } finally {
                    shaped.close();
                }
            }
        } finally {
            root.close();
        }
    }

    @Test
    public void temperaDrawHonorsPerShapeAlphaAndSkipsInvisibleShapes() {
        float[] recordedAlpha = {-1f};
        int[] drawCalls = {0};
        TemperaGraphics spy = new TemperaGraphics() {
            @Override public int save() { return 0; }
            @Override public int saveAlpha(float l, float t, float r, float b, float a) { return 0; }
            @Override public int saveInversion() { return 0; }
            @Override public void restoreToCount(int save) {}
            @Override public void translate(float x, float y) {}
            @Override public void rotate(float degrees) {}
            @Override public void scale(float x, float y) {}
            @Override public Geometry path(boolean evenOdd) {
                return new Geometry() {
                    @Override public void moveTo(float x, float y) {}
                    @Override public void lineTo(float x, float y) {}
                    @Override public void closeContour() {}
                    @Override public void circle(float x, float y, float r) {}
                    @Override public void finish() {}
                    @Override public void close() {}
                };
            }
            @Override public Gradient linear(float x0, float y0, float x1, float y1, int[] c, float[] s) {
                return () -> {};
            }
            @Override public void drawPath(Geometry p, int color, float alpha, float stroke, Gradient g) {
                drawCalls[0]++;
                recordedAlpha[0] = alpha;
            }
            @Override public void drawLines(float[] points, int color, float alpha, float stroke) {
                drawCalls[0]++;
                recordedAlpha[0] = alpha;
            }
            @Override public void drawRect(float l, float t, float r, float b, int c, float a) {}
            @Override public void drawRadial(float w, float h, float cx, float cy, float r, int[] c, float[] s, float a) {}
            @Override public void drawImage(Image img, float x, float y, float a) {}
            @Override public float measure(int w, float s, String t) { return 10f; }
            @Override public Text shape(int w, float s, String t) { return null; }
            @Override public void drawText(Text text, float x, float baseline, int color, float alpha) {}
            @Override public ImageDecoder imageDecoder() { return p -> null; }
            @Override public void close() {}
        };

        TemperaDraw.Graphic g = TemperaShapes.drawPolygonFill(
                new float[]{0f, 0f, 10f, 0f, 10f, 10f}, "#ffffff", 0.4f);
        g.alpha = 0.5f;
        g.paint(spy);
        assertEquals(1, drawCalls[0]);
        assertEquals(0.2f, recordedAlpha[0], 1e-5f);

        TemperaDraw.Graphic hidden = TemperaShapes.drawLines(
                TemperaShapes.line(0f, 0f, 10f, 10f), "#ffffff", 1f, 0f);
        hidden.paint(spy);
        assertEquals("zero-alpha shape should be skipped", 1, drawCalls[0]);
        g.close();
        hidden.close();
    }

    @Test
    public void splitOversizedDraftSplitsAtLargestPauseBetweenLines() throws Exception {
        // 7 lines (exceeds 6-line cap), with a huge 5-second pause between line 2 and line 3.
        double[] starts = {0.0, 1.0, 2.0, 8.0, 9.0, 10.0, 11.0};
        double[] ends   = {0.8, 1.8, 2.8, 8.8, 9.8, 10.8, 11.8};
        List<TemperaTypes.CompiledLine> lines = new java.util.ArrayList<>();
        for (int i = 0; i < starts.length; i++) {
            TemperaTypes.CompiledLine line = new TemperaTypes.CompiledLine(i);
            line.startTime = starts[i];
            line.endTime = ends[i];
            line.renderEndTime = ends[i];
            lines.add(line);
        }
        Class<?> draftClass = Class.forName(TemperaProgram.class.getName() + "$ParagraphDraft");
        java.lang.reflect.Constructor<?> ctor = draftClass.getDeclaredConstructor(List.class, String.class);
        ctor.setAccessible(true);
        Object draft = ctor.newInstance(lines, "gap");
        java.lang.reflect.Method split = TemperaProgram.class.getDeclaredMethod("splitOversizedDraft", draftClass);
        split.setAccessible(true);
        @SuppressWarnings("unchecked")
        List<?> result = (List<?>) split.invoke(null, draft);
        assertEquals(2, result.size());
        java.lang.reflect.Field linesField = draftClass.getDeclaredField("lines");
        linesField.setAccessible(true);
        List<?> firstChunk = (List<?>) linesField.get(result.get(0));
        assertEquals("must split right after the 5s pause (index 3)", 3, firstChunk.size());
    }

    @Test
    public void aperturePunchRowAndPosterChevronEmitInBoundsHatchedGeometry() {
        List<float[]> drawnLines = new java.util.ArrayList<>();
        TemperaGraphics spy = new TemperaGraphics() {
            @Override public int save() { return 0; }
            @Override public int saveAlpha(float l, float t, float r, float b, float a) { return 0; }
            @Override public int saveInversion() { return 0; }
            @Override public void restoreToCount(int save) {}
            @Override public void translate(float x, float y) {}
            @Override public void rotate(float degrees) {}
            @Override public void scale(float x, float y) {}
            @Override public Geometry path(boolean evenOdd) {
                return new Geometry() {
                    @Override public void moveTo(float x, float y) {}
                    @Override public void lineTo(float x, float y) {}
                    @Override public void closeContour() {}
                    @Override public void circle(float x, float y, float r) {}
                    @Override public void finish() {}
                    @Override public void close() {}
                };
            }
            @Override public Gradient linear(float x0, float y0, float x1, float y1, int[] c, float[] s) {
                return () -> {};
            }
            @Override public void drawPath(Geometry p, int color, float alpha, float stroke, Gradient g) {}
            @Override public void drawLines(float[] points, int color, float alpha, float stroke) {
                drawnLines.add(points);
            }
            @Override public void drawRect(float l, float t, float r, float b, int c, float a) {}
            @Override public void drawRadial(float w, float h, float cx, float cy, float r, int[] c, float[] s, float a) {}
            @Override public void drawImage(Image img, float x, float y, float a) {}
            @Override public float measure(int w, float s, String t) { return 10f; }
            @Override public Text shape(int w, float s, String t) { return null; }
            @Override public void drawText(Text text, float x, float baseline, int color, float alpha) {}
            @Override public ImageDecoder imageDecoder() { return p -> null; }
            @Override public void close() {}
        };

        TemperaPalette.Palette palette = TemperaPalette.resolve(
                new TemperaPalette.Theme("#F7F5EE", "#181818", "#555555", "#C44536"), "flat");

        java.util.Map<String, TemperaCompositions.Drawer> apertures = new java.util.HashMap<>();
        TemperaApertureCompositions.register(apertures);
        java.util.List<TemperaDraw.Graphic> punchNodes = new java.util.ArrayList<>();
        TemperaCompositionContext apertureCtx = new TemperaCompositionContext() {
            @Override public void add(TemperaDraw.Graphic node, TemperaBlocks.BlockOptions o, TemperaDraw.Graphic p) {
                punchNodes.add(node);
            }
            @Override public TemperaDraw.Graphic createGroup(float r, float x, float y) {
                return new TemperaDraw.Graphic();
            }
        };
        apertureCtx.palette = palette;
        apertureCtx.width = 400f;
        apertureCtx.height = 800f;
        apertureCtx.seed = 42;
        apertureCtx.bleed = 24f;
        apertures.get("punch-row").draw(apertureCtx);
        for (TemperaDraw.Graphic node : punchNodes) {
            node.alpha = 1f;
            node.paint(spy);
            node.close();
        }
        assertFalse("punch-row must draw lines", drawnLines.isEmpty());
        for (float[] pts : drawnLines) {
            for (int i = 1; i < pts.length; i += 2) {
                assertTrue("line Y must stay inside viewport height 800, got " + pts[i],
                        pts[i] >= 0f && pts[i] <= 800f);
            }
        }

        drawnLines.clear();
        java.util.Map<String, TemperaCompositions.Drawer> posters = new java.util.HashMap<>();
        TemperaPosterCompositions.register(posters);
        java.util.List<TemperaDraw.Graphic> posterNodes = new java.util.ArrayList<>();
        TemperaCompositionContext posterCtx = new TemperaCompositionContext() {
            @Override public void add(TemperaDraw.Graphic node, TemperaBlocks.BlockOptions o, TemperaDraw.Graphic p) {
                posterNodes.add(node);
            }
            @Override public TemperaDraw.Graphic createGroup(float r, float x, float y) {
                return new TemperaDraw.Graphic();
            }
        };
        posterCtx.palette = palette;
        posterCtx.width = 400f;
        posterCtx.height = 800f;
        posterCtx.seed = 42;
        posterCtx.bleed = 24f;
        posters.get("arrow-wedge").draw(posterCtx);
        for (TemperaDraw.Graphic node : posterNodes) {
            node.alpha = 1f;
            node.paint(spy);
            node.close();
        }
        int hatchedCount = 0;
        for (float[] pts : drawnLines) {
            if (pts.length > 6) hatchedCount++;
        }
        assertTrue("arrow-wedge split arms must both produce non-empty hatch lines, found " + hatchedCount,
                hatchedCount >= 2);
    }

    @Test
    public void pageRendererFadesOutroAndPreRollsOnDirectSeekAndRebuildsOnTuningChanges() {
        List<Float> saveAlphas = new java.util.ArrayList<>();
        int[] pathDraws = {0};
        TemperaGraphics spy = new TemperaGraphics() {
            @Override public int save() { return 0; }
            @Override public int saveAlpha(float l, float t, float r, float b, float a) {
                saveAlphas.add(a);
                return 0;
            }
            @Override public int saveInversion() { return 0; }
            @Override public void restoreToCount(int save) {}
            @Override public void translate(float x, float y) {}
            @Override public void rotate(float degrees) {}
            @Override public void scale(float x, float y) {}
            @Override public Geometry path(boolean evenOdd) {
                return new Geometry() {
                    @Override public void moveTo(float x, float y) {}
                    @Override public void lineTo(float x, float y) {}
                    @Override public void closeContour() {}
                    @Override public void circle(float x, float y, float r) {}
                    @Override public void finish() {}
                    @Override public void close() {}
                };
            }
            @Override public Gradient linear(float x0, float y0, float x1, float y1, int[] c, float[] s) {
                return () -> {};
            }
            @Override public void drawPath(Geometry p, int color, float alpha, float stroke, Gradient g) {
                pathDraws[0]++;
            }
            @Override public void drawLines(float[] points, int color, float alpha, float stroke) {}
            @Override public void drawRect(float l, float t, float r, float b, int c, float a) {}
            @Override public void drawRadial(float w, float h, float cx, float cy, float r, int[] c, float[] s, float a) {}
            @Override public void drawImage(Image img, float x, float y, float a) {}
            @Override public float measure(int w, float s, String t) { return 40f; }
            @Override public Text shape(int w, float s, String t) {
                return new Text() {
                    @Override public float width() { return 40f; }
                    @Override public float centeredBaseline() { return 0f; }
                    @Override public void close() {}
                };
            }
            @Override public void drawText(Text text, float x, float baseline, int color, float alpha) {}
            @Override public ImageDecoder imageDecoder() { return p -> null; }
            @Override public void close() {}
        };

        TemperaTypes.Shot s0 = new TemperaTypes.Shot();
        s0.id = "s0";
        s0.kind = "duo-split";
        s0.startTime = 2.0;
        s0.endTime = 5.0;
        s0.lyricEndTime = 4.5;
        s0.camera = new TemperaTypes.CameraKey(0f, 0f, 1f, 0f);
        s0.cameraEnd = new TemperaTypes.CameraKey(0f, 0f, 1f, 0f);

        TemperaTypes.Paragraph p0 = new TemperaTypes.Paragraph();
        p0.id = "p0";
        p0.kind = "verse";
        p0.startTime = 2.0;
        p0.endTime = 5.0;
        p0.shots.add(s0);
        TemperaTypes.Transition tOut = new TemperaTypes.Transition();
        tOut.kind = "cross-fade";
        tOut.startTime = 4.4;
        tOut.endTime = 5.0;
        p0.transitionOut = tOut;

        TemperaTypes.Shot s1 = new TemperaTypes.Shot();
        s1.id = "s1";
        s1.kind = "quad-split";
        s1.startTime = 5.0;
        s1.endTime = 8.0;
        s1.lyricEndTime = 7.5;
        s1.camera = new TemperaTypes.CameraKey(0f, 0f, 1f, 0f);
        s1.cameraEnd = new TemperaTypes.CameraKey(0f, 0f, 1f, 0f);

        TemperaTypes.Paragraph p1 = new TemperaTypes.Paragraph();
        p1.id = "p1";
        p1.kind = "chorus";
        p1.startTime = 5.0;
        p1.endTime = 8.0;
        p1.shots.add(s1);

        TemperaTypes.Program program = new TemperaTypes.Program();
        program.seed = "seed";
        program.paragraphs.add(p0);
        program.paragraphs.add(p1);

        TemperaPageRenderer preRollRenderer = new TemperaPageRenderer(spy);
        try {
            TemperaPalette.Theme theme = new TemperaPalette.Theme("#F7F5EE", "#181818", "#555555", "#C44536");
            preRollRenderer.setProgram(program, theme, null);
            // Direct seek into p0's preRoll window (t=4.6) must render incoming p1 alongside p0
            pathDraws[0] = 0;
            preRollRenderer.render(spy, 4.6, 1f, 400f, 800f, "Song", "Artist");
            int preRollPaths = pathDraws[0];
            assertTrue("preRoll direct seek should draw p0 and incoming p1 paths", preRollPaths >= 4);
        } finally {
            preRollRenderer.dispose();
        }

        TemperaPageRenderer renderer = new TemperaPageRenderer(spy);
        try {
            TemperaPalette.Theme theme = new TemperaPalette.Theme("#F7F5EE", "#181818", "#555555", "#C44536");
            renderer.setProgram(program, theme, null);

            // Mid-outro after last shot ends (8.0): cardAlpha fades cleanly via saveAlpha
            saveAlphas.clear();
            renderer.render(spy, 8.2, 1f, 400f, 800f, "Song", "Artist");
            assertTrue("outro handoff should fade idle card in cleanly",
                    saveAlphas.stream().anyMatch(a -> a > 0.05f && a < 0.95f));

            // After outro handoff completes (> 8.0 + 1.1): only idle card paints
            saveAlphas.clear();
            renderer.render(spy, 12.0, 1f, 400f, 800f, "Song", "Artist");
            assertTrue("settled outro must paint full idle card without saveAlpha fade", saveAlphas.isEmpty());

            // setTuning from null colorMode -> "gradient" must trigger clearScenes without NPE
            TemperaTuning grad = new TemperaTuning();
            grad.colorMode = "gradient";
            grad.layerImageFrequency = 2;
            grad.layerImageDepth = "above";
            renderer.setTuning(grad);
            renderer.render(spy, 5.5, 1f, 400f, 800f, "Song", "Artist");
        } finally {
            renderer.dispose();
        }
    }
}
