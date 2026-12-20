package local.maple.monitor;

import android.app.Application;

import java.io.IOException;
import java.io.InputStream;

/** 页面和服务在同一进程的主线程上取得同一轮会话，停止后仅在内存中保留结果。 */
public final class MonitorApplication extends Application {
    private Session session;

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
