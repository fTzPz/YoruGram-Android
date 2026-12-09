package app.arigram.vpn;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.view.View;

/** Decorative Orbit insignia. Connection status remains available as text. */
final class OrbitArt extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path shield = new Path();
    private final Path mark = new Path();
    private final boolean verified;

    OrbitArt(Context context, boolean verified) {
        super(context);
        this.verified = verified;
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        shield.moveTo(100, 26);
        shield.quadTo(125, 40, 145, 41);
        shield.quadTo(147, 98, 100, 129);
        shield.quadTo(53, 98, 55, 41);
        shield.quadTo(75, 40, 100, 26);
        shield.close();
        mark.moveTo(78, 93);
        mark.lineTo(98, 57);
        mark.quadTo(100, 53, 103, 58);
        mark.lineTo(125, 93);
        mark.quadTo(102, 80, 78, 93);
        mark.close();
        mark.moveTo(92, 82);
        mark.lineTo(101, 69);
        mark.lineTo(110, 82);
        mark.quadTo(101, 78, 92, 82);
        mark.close();
        mark.setFillType(Path.FillType.EVEN_ODD);
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float scale = Math.min(getWidth() / 200f, getHeight() / 154f);
        if (scale <= 0f) return;
        canvas.save();
        canvas.translate((getWidth() - 200 * scale) / 2f, (getHeight() - 154 * scale) / 2f);
        canvas.scale(scale, scale);
        int accent = verified ? 0xff54f1d7 : 0xffa386ff;
        paint.setStyle(Paint.Style.FILL);
        paint.setShader(new RadialGradient(100, 73, 78,
                new int[]{0xa05244d4, 0x321263a2, 0x001263a2}, null, Shader.TileMode.CLAMP));
        canvas.drawCircle(100, 73, 78, paint);
        paint.setShader(null);
        for (int latitude = -5; latitude <= 5; latitude++) {
            double angle = latitude * Math.PI / 14;
            float radius = 65f * (float) Math.cos(angle);
            float y = 69f + 62f * (float) Math.sin(angle);
            for (int longitude = -7; longitude <= 7; longitude++) {
                double meridian = longitude * Math.PI / 16;
                paint.setColor(((longitude + latitude) % 3 == 0 ? 0x83 : 0x40) << 24 | 0x79dfff);
                canvas.drawCircle(100 + radius * (float) Math.sin(meridian), y, 0.9f, paint);
            }
        }
        paint.setShader(new LinearGradient(56, 30, 144, 126, 0xff493194, 0xff171732, Shader.TileMode.CLAMP));
        canvas.drawPath(shield, paint);
        paint.setShader(null);
        paint.setStyle(Paint.Style.STROKE);
        paint.setColor(0x608857fa);
        paint.setStrokeWidth(6);
        canvas.drawPath(shield, paint);
        paint.setStrokeWidth(1.7f);
        paint.setColor(0xffcbb5ff);
        canvas.drawPath(shield, paint);
        canvas.save();
        canvas.rotate(-15, 100, 96);
        paint.setStrokeWidth(5);
        paint.setColor(0x486ccfff);
        canvas.drawArc(12, 72, 188, 120, 174, -222, false, paint);
        paint.setStrokeWidth(1.65f);
        paint.setColor(accent);
        canvas.drawArc(12, 72, 188, 120, 174, -222, false, paint);
        canvas.restore();
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xffe6d9ff);
        canvas.drawPath(mark, paint);
        canvas.restore();
    }
}
