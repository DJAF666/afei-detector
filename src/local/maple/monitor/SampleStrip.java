package local.maple.monitor;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.View;

/** 每格对应检测中的一秒。没有快照更新时只移入空格，绝不复制上一秒的读数。 */
public final class SampleStrip extends View {
    private final int[] marks = new int[Engine.SECONDS];
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int unknown, valid, event;

    public SampleStrip(Context context, AttributeSet attrs) {
        super(context, attrs);
        unknown = context.getColor(R.color.secondary);
        valid = context.getColor(R.color.action);
        event = context.getColor(R.color.alert);
    }

    void update(Engine.Snapshot snapshot, long now) {
        int shift = (int) Math.min(marks.length, Math.max(0, now / 1000 - snapshot.time / 1000));
        int seconds = 0, events = 0;
        boolean changed = getContentDescription() == null;
        for (int i = 0; i < marks.length; i++) {
            int index = i + shift;
            int mark = index < marks.length ? snapshot.seconds[index] : Engine.UNKNOWN;
            changed |= marks[i] != mark;
            marks[i] = mark;
            if (mark != Engine.UNKNOWN) seconds++;
            if (mark == Engine.EVENT) events++;
        }
        if (!changed) return;
        setContentDescription(getContext().getString(R.string.strip_description,
                marks.length, seconds, events, marks.length - seconds));
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float step = (float) getWidth() / marks.length;
        float halfWidth = step * 0.32f;
        float mid = getHeight() / 2f;
        for (int i = 0; i < marks.length; i++) {
            float x = (i + 0.5f) * step;
            int mark = marks[i];
            float height = mark == Engine.EVENT ? mid : mark == Engine.VALID ? mid * 0.56f : mid * 0.14f;
            paint.setColor(mark == Engine.EVENT ? event : mark == Engine.VALID ? valid : unknown);
            canvas.drawRoundRect(x - halfWidth, mid - height, x + halfWidth, mid + height,
                    halfWidth, halfWidth, paint);
        }
    }
}
