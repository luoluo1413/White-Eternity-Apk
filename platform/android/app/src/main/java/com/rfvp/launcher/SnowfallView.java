package com.rfvp.launcher;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.util.AttributeSet;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Random;

/**
 * 轻量化冬日真雪花飘落背景层（专为《星辰恋曲的白色永恒》粉白启动页定制）：
 * - 启动时预渲染 4 张带羽化光晕的精致六角树枝雪晶 + 柔焦光斑贴图（彻底告别硬边“水弹”圆球）；
 * - 支持缓慢自转、远近景深透明度与左右柔摆，零 GC 分配，切进游戏后自动停帧零耗电。
 */
public final class SnowfallView extends View {

    private static final int FLAKE_COUNT = 34;

    private static final class Flake {
        float x;
        float y;
        float size;
        float speedY;
        float swayAmp;
        float swaySpeed;
        float phase;
        float angle;
        float rotSpeed;
        int alpha;
        int spriteIdx;
    }

    private final Flake[] flakes = new Flake[FLAKE_COUNT];
    private final Paint spritePaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Random rng = new Random();

    // 0: 冰晶蓝精致雪花, 1: 樱花粉精致雪花, 2: 柔焦冰白光斑, 3: 柔焦淡粉光斑
    private Bitmap[] sprites;
    private float density = 1f;
    private long lastFrameNs = 0L;
    private float elapsedSec = 0f;
    private boolean initialized = false;
    private boolean running = false;

    public SnowfallView(Context context) {
        super(context);
        init(context);
    }

    public SnowfallView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        init(context);
    }

    public SnowfallView(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init(context);
    }

    private void init(Context context) {
        density = context.getResources().getDisplayMetrics().density;
        for (int i = 0; i < FLAKE_COUNT; i++) {
            flakes[i] = new Flake();
        }
        sprites = new Bitmap[] {
                buildCrystalSprite(64, 0xFF7CB7F7, 0x80BAE6FD), // 冰晶蓝六瓣树枝雪花
                buildCrystalSprite(64, 0xFFF28AB2, 0x80FBCFE8), // 樱花粉六瓣树枝雪花
                buildBokehSprite(40, 0xCC93C5FD, 0x44DBEAFE),   // 柔焦冰蓝小光晕
                buildBokehSprite(40, 0xCCF9A8D4, 0x44FCE7F3)    // 柔焦淡粉小光晕
        };
    }

    /** 预渲染一片带分支与柔光的六角树枝雪花贴图 */
    private static Bitmap buildCrystalSprite(int size, int coreColor, int glowColor) {
        Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        float cx = size * 0.5f;
        float cy = size * 0.5f;
        float r = size * 0.42f;

        // 底层柔和羽化光晕
        Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
        glow.setShader(new RadialGradient(
                cx, cy, size * 0.48f,
                new int[] { glowColor, 0x00FFFFFF },
                new float[] { 0.15f, 1.0f },
                Shader.TileMode.CLAMP
        ));
        c.drawCircle(cx, cy, size * 0.48f, glow);

        // 六角主干 + 两级 V 形分叉 + 中心小六边形
        Paint arm = new Paint(Paint.ANTI_ALIAS_FLAG);
        arm.setStyle(Paint.Style.STROKE);
        arm.setStrokeCap(Paint.Cap.ROUND);
        arm.setColor(coreColor);

        for (int i = 0; i < 6; i++) {
            c.save();
            c.rotate(i * 60f, cx, cy);

            // 主干
            arm.setStrokeWidth(size * 0.036f);
            c.drawLine(cx, cy, cx, cy - r, arm);

            // 第一级分叉（靠外）
            arm.setStrokeWidth(size * 0.028f);
            float b1y = cy - r * 0.68f;
            float b1len = r * 0.28f;
            c.drawLine(cx, b1y, cx - b1len * 0.72f, b1y - b1len * 0.70f, arm);
            c.drawLine(cx, b1y, cx + b1len * 0.72f, b1y - b1len * 0.70f, arm);

            // 第二级分叉（靠中）
            float b2y = cy - r * 0.40f;
            float b2len = r * 0.24f;
            c.drawLine(cx, b2y, cx - b2len * 0.72f, b2y - b2len * 0.70f, arm);
            c.drawLine(cx, b2y, cx + b2len * 0.72f, b2y - b2len * 0.70f, arm);

            // 中心六角小连接边
            arm.setStrokeWidth(size * 0.022f);
            float hexR = r * 0.22f;
            float nx = (float) (Math.sin(Math.PI / 3.0) * hexR);
            float ny = (float) (Math.cos(Math.PI / 3.0) * hexR);
            c.drawLine(cx, cy - hexR, cx + nx, cy - ny, arm);

            c.restore();
        }

        // 中心亮白微晶高光
        Paint center = new Paint(Paint.ANTI_ALIAS_FLAG);
        center.setColor(0xE6FFFFFF);
        c.drawCircle(cx, cy, size * 0.055f, center);

        return bmp;
    }

    /** 预渲染柔焦羽化雪光斑（边缘完全融化，无硬边） */
    private static Bitmap buildBokehSprite(int size, int innerColor, int midColor) {
        Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        float cx = size * 0.5f;
        float cy = size * 0.5f;
        float r = size * 0.48f;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new RadialGradient(
                cx, cy, r,
                new int[] { 0xE6FFFFFF, innerColor, midColor, 0x00FFFFFF },
                new float[] { 0.0f, 0.28f, 0.62f, 1.0f },
                Shader.TileMode.CLAMP
        ));
        c.drawCircle(cx, cy, r, p);
        return bmp;
    }

    private void seedFlake(Flake f, int w, int h, boolean randomY) {
        boolean isCrystal = (rng.nextInt(10) < 6); // 60% 精致六瓣雪花，40% 柔焦小光斑
        if (isCrystal) {
            f.spriteIdx = rng.nextBoolean() ? 0 : 1;
            f.size = (11f + rng.nextFloat() * 11f) * density; // 11dp ~ 22dp
            f.alpha = 135 + rng.nextInt(90);
            f.rotSpeed = (rng.nextBoolean() ? 1f : -1f) * (12f + rng.nextFloat() * 26f);
        } else {
            f.spriteIdx = rng.nextBoolean() ? 2 : 3;
            f.size = (5f + rng.nextFloat() * 7f) * density; // 5dp ~ 12dp 远景柔光
            f.alpha = 95 + rng.nextInt(85);
            f.rotSpeed = 0f;
        }
        f.x = rng.nextFloat() * w;
        f.y = randomY ? (rng.nextFloat() * h) : (-f.size - rng.nextFloat() * 40f * density);
        f.speedY = (12f + rng.nextFloat() * 20f) * density;
        f.swayAmp = (8f + rng.nextFloat() * 16f) * density;
        f.swaySpeed = 0.55f + rng.nextFloat() * 0.95f;
        f.phase = rng.nextFloat() * 6.2831853f;
        f.angle = rng.nextFloat() * 360f;
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w > 0 && h > 0) {
            for (Flake f : flakes) {
                seedFlake(f, w, h, true);
            }
            initialized = true;
        }
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        running = (getVisibility() == VISIBLE);
        lastFrameNs = 0L;
        if (running) {
            postInvalidateOnAnimation();
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        running = false;
        super.onDetachedFromWindow();
    }

    @Override
    protected void onVisibilityChanged(@NonNull View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        running = isAttachedToWindow() && visibility == VISIBLE;
        lastFrameNs = 0L;
        if (running) {
            postInvalidateOnAnimation();
        }
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (!initialized || sprites == null || w <= 0 || h <= 0) {
            return;
        }

        long now = System.nanoTime();
        float dt = (lastFrameNs == 0L) ? 0.016f : Math.min(0.05f, (now - lastFrameNs) * 1e-9f);
        lastFrameNs = now;
        elapsedSec += dt;

        for (Flake f : flakes) {
            f.y += f.speedY * dt;
            f.angle = (f.angle + f.rotSpeed * dt) % 360f;
            if (f.y - f.size > h) {
                seedFlake(f, w, h, false);
            }

            float drawX = f.x + (float) Math.sin(elapsedSec * f.swaySpeed + f.phase) * f.swayAmp;
            Bitmap bmp = sprites[f.spriteIdx];
            float half = f.size * 0.5f;
            float scale = f.size / bmp.getWidth();

            spritePaint.setAlpha(f.alpha);
            canvas.save();
            canvas.translate(drawX, f.y);
            if (f.rotSpeed != 0f) {
                canvas.rotate(f.angle);
            }
            canvas.scale(scale, scale);
            canvas.drawBitmap(bmp, -bmp.getWidth() * 0.5f, -bmp.getHeight() * 0.5f, spritePaint);
            canvas.restore();
        }

        if (running) {
            postInvalidateOnAnimation();
        }
    }
}
