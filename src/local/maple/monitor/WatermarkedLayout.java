package local.maple.monitor;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Shader;
import android.util.AttributeSet;
import android.widget.LinearLayout;

/** 只在页面内绘制 @AFDK666，不增加触摸目标、无障碍节点或系统悬浮窗。 */
public final class WatermarkedLayout extends LinearLayout {
    private final Paint relief = new Paint();

    public WatermarkedLayout(Context context, AttributeSet attrs) {
        super(context, attrs);
        // 两行交错的透明浮雕共用一块密度适配的纹理，刷新检测结果时无需重新排字或计算阴影。
        Bitmap tile = BitmapFactory.decodeResource(getResources(), R.drawable.afdk666_relief);
        relief.setShader(new BitmapShader(tile, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT));
    }

    @Override
    protected void dispatchDraw(Canvas canvas) {
        super.dispatchDraw(canvas);
        int width = getWidth() - getPaddingLeft() - getPaddingRight();
        int height = getHeight() - getPaddingTop() - getPaddingBottom();
        int center = width / 2;
        // 纹理原点对齐内容区上沿中点，不随列表滚动，也不覆盖系统栏留白。
        int saved = canvas.save();
        canvas.translate(getPaddingLeft() + center, getPaddingTop());
        canvas.drawRect(-center, 0, width - center, height, relief);
        canvas.restoreToCount(saved);
    }
}
