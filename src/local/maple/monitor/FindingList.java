package local.maple.monitor;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/** 以检测点和证据键保存两级展开状态，刷新计数或严重性排序都不改变用户的选择。 */
final class FindingList {
    private final LinearLayout list;
    private final Context context;
    private final FindingDetails details;
    private final Consumer<Engine.Finding> inspect;
    private final Set<String> openGroups = new HashSet<>();
    private final Set<String> openRecords = new HashSet<>();
    private long round;

    FindingList(LinearLayout list, FindingDetails details, Consumer<Engine.Finding> inspect) {
        this.list = list;
        this.context = list.getContext();
        this.details = details;
        this.inspect = inspect;
    }

    void render(Map<String, MonitorState.Group> groups, long epoch) {
        if (epoch != round || groups.isEmpty()) {
            openGroups.clear();
            openRecords.clear();
            round = epoch;
        }
        trim(list, groups.size());
        int index = 0;
        for (Map.Entry<String, MonitorState.Group> entry : groups.entrySet()) {
            View row = rowAt(list, index++, R.layout.finding_group);
            String point = entry.getKey();
            MonitorState.Group group = entry.getValue();
            if (row.getTag() instanceof MonitorState.Group) {
                MonitorState.Group prior = (MonitorState.Group) row.getTag();
                if (prior.records.equals(group.records)) continue;
            }
            row.setTag(group);
            bindGroup(row, point, group);
        }
    }

    private void bindGroup(View row, String point, MonitorState.Group group) {
        Engine.Finding primary = group.records.get(0);
        TextView title = row.findViewById(R.id.group_title);
        title.setTextColor(color(primary));
        String label = context.getString(R.string.finding_title, details.grade(primary), primary.sample.rule.title);
        MonitorPanel.setText(title, label);
        String summary = context.getString(R.string.group_summary, group.records.size(), group.triggers);
        if (primary.sample.cross != null) {
            Set<Integer> targets = new HashSet<>();
            for (Engine.Finding record : group.records) targets.add(record.sample.cross.pid);
            summary = context.getString(R.string.cross_group_targets, targets.size(), summary);
        } else if (primary.sample.process == null && !group.collectorPids.isEmpty()) {
            summary = context.getString(R.string.group_processes, group.collectorPids.size(), summary);
        }
        MonitorPanel.setText(row.findViewById(R.id.group_summary), summary);
        View header = row.findViewById(R.id.group_header);
        header.setOnClickListener(v -> {
            toggle(openGroups, point);
            showGroup(row, point, group);
        });
        showGroup(row, point, group);
    }

    private void showGroup(View row, String point, MonitorState.Group group) {
        boolean open = openGroups.contains(point);
        LinearLayout records = row.findViewById(R.id.records);
        records.setVisibility(open ? View.VISIBLE : View.GONE);
        row.findViewById(R.id.caret).setRotation(open ? 180 : 0);
        TextView title = row.findViewById(R.id.group_title);
        TextView summary = row.findViewById(R.id.group_summary);
        row.findViewById(R.id.group_header).setContentDescription(title.getText() + "，" + summary.getText()
                + "，" + context.getString(open ? R.string.collapse_group : R.string.expand_group));
        if (!open) return;
        trim(records, group.records.size());
        for (int i = 0; i < group.records.size(); i++) {
            View record = rowAt(records, i, R.layout.finding);
            Engine.Finding finding = group.records.get(i);
            if (record.getTag() != finding) bindRecord(record, finding);
        }
    }

    private void bindRecord(View row, Engine.Finding finding) {
        row.setTag(finding);
        TextView grade = row.findViewById(R.id.finding_grade);
        grade.setTextColor(color(finding));
        MonitorPanel.setText(grade, context.getString(R.string.record_grade, details.grade(finding), finding.times));
        MonitorPanel.setText(row.findViewById(R.id.finding_time), MonitorState.clock(finding.first));
        MonitorPanel.setText(row.findViewById(R.id.finding_title), finding.sample.rule.title);
        MonitorPanel.setText(row.findViewById(R.id.finding_summary), details.summary(finding));
        TextView pid = row.findViewById(R.id.finding_pid);
        Engine.Origin origin = finding.sample.value.origin;
        int slot = finding.sample.slot;
        PidWindow.Hit target = finding.sample.process;
        CrossScan.Hit cross = finding.sample.cross;
        pid.setVisibility(target == null && cross == null && origin == null && slot == 0 ? View.GONE : View.VISIBLE);
        if (target != null) MonitorPanel.setText(pid, context.getString(R.string.record_target_pid, target.pid));
        else if (cross != null) MonitorPanel.setText(pid, context.getString(R.string.record_target_pid, cross.pid));
        else if (slot > 0) MonitorPanel.setText(pid, context.getString(R.string.record_slot, slot));
        else if (origin != null) MonitorPanel.setText(pid, context.getString(R.string.record_pid, origin.pid));
        row.setOnClickListener(v -> {
            toggle(openRecords, finding.key);
            showRecord(row, finding);
        });
        row.setOnLongClickListener(v -> details.copy(finding));
        row.findViewById(R.id.inspect).setOnClickListener(v -> inspect.accept(finding));
        showRecord(row, finding);
    }

    private void showRecord(View row, Engine.Finding finding) {
        boolean open = openRecords.contains(finding.key);
        TextView detail = row.findViewById(R.id.finding_detail);
        detail.setVisibility(open ? View.VISIBLE : View.GONE);
        if (open) detail.setText(details.fields(finding));
        TextView label = row.findViewById(R.id.expand_detail);
        label.setText(open ? R.string.collapse_detail : R.string.expand_detail);
    }

    private int color(Engine.Finding finding) {
        return context.getColor(finding.grade == RuleBook.ALERT ? R.color.alert : R.color.watch);
    }

    private static void toggle(Set<String> keys, String key) {
        if (!keys.remove(key)) keys.add(key);
    }

    private static void trim(LinearLayout container, int size) {
        int count = container.getChildCount();
        if (count > size) container.removeViews(size, count - size);
    }

    private static View rowAt(LinearLayout container, int index, int layout) {
        if (index == container.getChildCount()) LayoutInflater.from(container.getContext()).inflate(layout, container);
        return container.getChildAt(index);
    }
}
