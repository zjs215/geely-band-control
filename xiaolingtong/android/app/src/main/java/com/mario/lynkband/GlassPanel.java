package com.mario.lynkband;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.LinearLayout;

/** Draws the glass behind the controls, using a shared, low-resolution copy of the fixed artwork. */
final class GlassPanel extends LinearLayout {
    static final class Backdrop {
        final View image, shade;
        Bitmap sample;
        private boolean dirty = true;
        private final int step;

        Backdrop(View image, View shade) {
            this.image = image;
            this.shade = shade;
            step = Math.max(2, Math.round(6 * image.getResources().getDisplayMetrics().density));
        }

        void changed() { dirty = true; }

        Bitmap texture() {
            int width = image.getWidth(), height = image.getHeight();
            if (!dirty || width == 0 || height == 0) return sample;
            // The foreground motion and all text remain live in their own layers.
            int w = Math.max(1, (width + step - 1) / step);
            int h = Math.max(1, (height + step - 1) / step);
            Bitmap next = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            Canvas snapshot = new Canvas(next);
            snapshot.scale(w / (float) width, h / (float) height);
            image.draw(snapshot);
            shade.draw(snapshot);
            sample = next;
            dirty = false;
            return next;
        }
    }

    private final Backdrop backdrop;
    private final boolean night;
    private final float density, radius;
    private final Paint lens = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF outer = new RectF(), inner = new RectF();
    private final Path bevel = new Path();
    private final int[] imageOrigin = new int[2], panelOrigin = new int[2];
    private final Matrix matrix = new Matrix();
    private Bitmap texture;

    GlassPanel(Context context, Backdrop backdrop, boolean night) {
        super(context);
        this.backdrop = backdrop;
        this.night = night;
        density = getResources().getDisplayMetrics().density;
        radius = 23 * density;
        setOrientation(VERTICAL);
        setWillNotDraw(false);
        setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radius);
            }
        });
        setClipToOutline(true);
        rim.setStyle(Paint.Style.STROKE);
        rim.setStrokeWidth(1.15f * density);
    }

    @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        super.onSizeChanged(w, h, oldW, oldH);
        if (w <= 0 || h <= 0) return;
        float inset = rim.getStrokeWidth() / 2;
        outer.set(inset, inset, w - inset, h - inset);
        inner.set(outer);
        inner.inset(2.5f * density, 2.5f * density);
        bevel.rewind();
        bevel.setFillType(Path.FillType.EVEN_ODD);
        bevel.addRoundRect(outer, radius, radius, Path.Direction.CW);
        bevel.addRoundRect(inner, radius - 2.5f * density, radius - 2.5f * density, Path.Direction.CW);
        rim.setShader(new LinearGradient(0, 0, w, h,
                night ? new int[]{0xd4ffffff, 0x386d8599, 0x17495b75, 0x94d5eeff}
                        : new int[]{0xfaffffff, 0x9cffffff, 0x40577388, 0xe3ffffff},
                new float[]{0, .37f, .62f, 1}, Shader.TileMode.CLAMP));
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        Bitmap sample = backdrop.texture();
        if (sample != null) {
            if (sample != texture) {
                texture = sample;
                lens.setShader(new BitmapShader(sample, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP));
            }
            backdrop.image.getLocationInWindow(imageOrigin);
            getLocationInWindow(panelOrigin);
            // Only the curved rim bends the artwork. The center exposes the live theme.
            lens.setAlpha(205);
            positionLens(1.16f);
            canvas.drawPath(bevel, lens);
        }
        canvas.drawRoundRect(outer, radius, radius, rim);
    }

    private void positionLens(float zoom) {
        float dx = imageOrigin[0] - panelOrigin[0], dy = imageOrigin[1] - panelOrigin[1];
        matrix.setScale(zoom * backdrop.image.getWidth() / texture.getWidth(),
                zoom * backdrop.image.getHeight() / texture.getHeight());
        matrix.postTranslate(dx * zoom + outer.centerX() * (1 - zoom),
                dy * zoom + outer.centerY() * (1 - zoom));
        lens.getShader().setLocalMatrix(matrix);
    }
}
