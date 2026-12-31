package mt.tagseek;

import android.graphics.*;
import android.graphics.drawable.Drawable;

final class PixelFrame extends Drawable {
  private final Paint paint = new Paint();
  private final int unit, face, edge;
  private final boolean button;
  private boolean pressed, focused;

  PixelFrame(int unit, int face, int edge, boolean button) {
    this.unit = unit;
    this.face = face;
    this.edge = edge;
    this.button = button;
  }

  @Override public boolean isStateful() { return button; }

  @Override protected boolean onStateChange(int[] states) {
    pressed = focused = false;
    for (int state : states) {
      if (state == android.R.attr.state_pressed) pressed = true;
      if (state == android.R.attr.state_focused) focused = true;
    }
    invalidateSelf();
    return true;
  }

  private void layer(Canvas canvas, int inset, int top, int bottom, int color) {
    Rect b = getBounds();
    int x = b.left + inset * unit, y = b.top + top * unit;
    int r = b.right - inset * unit, end = b.bottom - bottom * unit;
    paint.setColor(color);
    canvas.drawRect(x + 2*unit, y, r - 2*unit, end, paint);
    canvas.drawRect(x + unit, y + unit, r - unit, end - unit, paint);
    canvas.drawRect(x, y + 2*unit, r, end - 2*unit, paint);
  }

  @Override public void draw(Canvas canvas) {
    int depth = button && !pressed ? 2 : 0;
    layer(canvas, 0, 0, 0, 0xff0a071b);
    layer(canvas, 0, 0, depth, focused ? 0xffffce62 : edge);
    layer(canvas, 1, 1, depth + 1, face);
    if (pressed) layer(canvas, 1, 1, 1, 0x33000000);
  }

  @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); invalidateSelf(); }
  @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); invalidateSelf(); }
  @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
