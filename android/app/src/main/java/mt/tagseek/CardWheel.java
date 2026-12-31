package mt.tagseek;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import org.json.JSONArray;
import org.json.JSONObject;

/** Animates the server's committed result. No random choices happen on the phone. */
final class CardWheel extends View {
  private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final JSONArray slices;
  private final float[] sweeps;
  private final float finish;
  private final String result;

  CardWheel(Context context, JSONObject spin) {
    super(context);
    paint.setTypeface(getResources().getFont(R.font.game_text));
    slices = spin.optJSONArray("slices");
    sweeps = new float[slices.length()];
    int index = spin.optInt("index");
    float rotation = 1440;
    for (int i = 0; i < slices.length(); i++) {
      sweeps[i] = (float) slices.optJSONObject(i).optDouble("degrees", 360.0 / slices.length());
      if (i < index) rotation -= sweeps[i];
    }
    finish = rotation - sweeps[index] / 2;
    result = slices.optJSONObject(index).optString("name");
    setContentDescription("Wheel result: " + result);
  }

  @Override protected void onMeasure(int width, int height) {
    int size = Math.min(MeasureSpec.getSize(width), (int) (300 * getResources().getDisplayMetrics().density));
    setMeasuredDimension(MeasureSpec.getSize(width), size);
  }

  @Override protected void onAttachedToWindow() {
    super.onAttachedToWindow();
    android.animation.ValueAnimator spin = android.animation.ValueAnimator.ofFloat(0, finish);
    spin.setInterpolator(new DecelerateInterpolator(2));
    spin.setDuration(1900);
    spin.addUpdateListener(a -> {
      angle = (float) a.getAnimatedValue();
      invalidate();
    });
    spin.start();
  }

  private float angle;

  @Override protected void onDraw(Canvas canvas) {
    super.onDraw(canvas);
    float r = Math.min(getWidth(), getHeight()) * .43f;
    canvas.translate(getWidth() / 2f, getHeight() / 2f);
    canvas.save();
    canvas.rotate(angle - 90);
    for (int i = 0; i < slices.length(); i++) {
      float sweep = sweeps[i];
      JSONObject card = slices.optJSONObject(i);
      boolean curse = card.optString("kind").equals("curse");
      paint.setColor(curse ? 0xffae2362 : i % 2 == 0 ? 0xff12646b : 0xff503395);
      canvas.drawArc(-r, -r, r, r, 0, sweep, true, paint);
      paint.setColor(0xff160f2c);
      paint.setStrokeWidth(2);
      canvas.drawLine(0, 0, r, 0, paint);
      canvas.rotate(sweep / 2);
      paint.setColor(0xffffffff);
      paint.setTextSize(Math.min(r * .10f, r * sweep / 150));
      paint.setFakeBoldText(true);
      String label = card.optString("name");
      if (paint.measureText(label) > r * .78f)
        paint.setTextSize(paint.getTextSize() * .78f * r / paint.measureText(label));
      canvas.drawText(label, r * .15f, paint.getTextSize() * .32f, paint);
      canvas.rotate(sweep / 2);
    }
    canvas.restore();
    paint.setColor(0xffffd66b);
    canvas.drawCircle(0, 0, r * .11f, paint);
    Path pointer = new Path();
    pointer.moveTo(-r * .10f, -r * 1.10f);
    pointer.lineTo(r * .10f, -r * 1.10f);
    pointer.lineTo(0, -r * .86f);
    pointer.close();
    canvas.drawPath(pointer, paint);
  }
}
