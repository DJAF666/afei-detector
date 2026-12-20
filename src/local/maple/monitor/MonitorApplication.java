package local.maple.monitor;

import android.app.Application;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.FileAlreadyExistsException;
import java.util.concurrent.atomic.AtomicBoolean;

/** 页面和服务在同一进程的主线程上取得同一轮会话，停止后仅在内存中保留结果。 */
public final class MonitorApplication extends Application {
    private Session session;
    private UpdateTask updates;
    private final AtomicBoolean printing = new AtomicBoolean();

    boolean printing() { return printing.get(); }

    UpdateTask updates() {
        if (updates == null) updates = new UpdateTask(this);
        return updates;
    }

    // 工作线程只持有应用和已冻结的文本；旋转或切后台不会取消写入或重取检测读数。
    boolean printDetection(byte[] report) {
        if (!printing.compareAndSet(false, true)) return false;
        Thread writer = new Thread(() -> {
            int message = R.string.print_done;
            try {
                DetectionPrintStore.write(this, report);
            } catch (FileAlreadyExistsException conflict) {
                message = R.string.print_conflict;
            } catch (IOException | RuntimeException failure) {
                message = R.string.print_failed;
            } finally {
                printing.set(false);
            }
            int feedback = message;
            new Handler(Looper.getMainLooper()).post(() ->
                    Toast.makeText(this, feedback, Toast.LENGTH_LONG).show());
        }, "阿飞检测-打印");
        try {
            writer.start();
        } catch (RuntimeException failure) {
            printing.set(false);
            Toast.makeText(this, R.string.print_failed, Toast.LENGTH_LONG).show();
        }
        return true;
    }

    Session session() throws IOException {
        if (session == null) {
            try (InputStream rules = getAssets().open("rules.tsv");
                 InputStream families = getAssets().open("families.tsv")) {
                String subject = Engine.identity(android.os.Process.myPid(), android.os.Process.myUid(),
                        android.os.Process.getStartElapsedRealtime());
                session = new Session(new RuleBook(rules, families), subject, android.os.SystemClock::elapsedRealtime);
            }
        }
        return session;
    }

    // 服务不能因系统重投递或旧通知而创建新一轮检测。
    Session currentSession() {
        return session;
    }
}
