package app.voidhack.extension.applemusic.canvas;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.SystemClock;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.TextView;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Vị trí của tên bài, nghệ sĩ và dòng lời bên dưới. */
final class TitleBlock {
    /** Khoảng cách từ tên nghệ sĩ xuống dòng lời; tăng để hạ lời, giảm để xa thanh thời lượng. */
    private static final float LYRIC_GAP_DP = 10f;
    private final Map<ViewGroup, Boolean> unclipped = new LinkedHashMap<>();
    private TextView lyric;
    private View title, subtitle;
    private float offset;
    private final List<View> buttons = new ArrayList<>();
    private long nextSearch;
    private Object measuredFor;
    private int rows = 1, measuredWidth;
    private long lastFrame, lineAt;
    private int shownLine = Integer.MIN_VALUE;
    private float lyricTop;
    private static final float LINE_ANIM_MS = 280f;

    /** Tên bài đang bị dời khỏi chỗ mặc định (player đang ẩn hoặc đang chừa chỗ cho lời). */
    boolean displaced() {
        return offset != 0f;
    }

    void update(Activity a, ViewGroup root) {
        View container = find(a, root, "player_container");
        if (container == null) return;
        View newTitle = find(a, container, "title"), newSubtitle = find(a, container, "subtitle");
        if (newTitle != title || newSubtitle != subtitle) {
            reset();
            title = newTitle;
            subtitle = newSubtitle;
        }
        if (title == null || subtitle == null) return;
        float d = a.getResources().getDisplayMetrics().density;
        View artwork = find(a, root, "artwork_container");
        boolean open = artwork != null && artwork.isShown();
        List<Lyrics.Line> lines = Lyrics.current;
        // Chỉ hiện dòng lời khi Canvas đang chạy và player đã ẩn; Now Playing mặc định giữ nguyên.
        boolean hidden = PlayerGestures.stage != null && PlayerGestures.stage.isHidden();
        boolean withLyric = open && hidden && !lines.isEmpty()
            && CanvasSettings.preferences(a).getBoolean("lyric_line", true);

        if (lyric == null || lyric.getParent() != root) {
            if (lyric != null && lyric.getParent() != null) ((ViewGroup) lyric.getParent()).removeView(lyric);
            lyric = new TextView(a);
            lyric.setTextSize(19);
            lyric.setTypeface(Typeface.DEFAULT_BOLD);
            // Nghiêng bằng nét vẽ nên áp dụng được cả với font không có bản nghiêng.
            lyric.getPaint().setTextSkewX(-0.22f);
            shownLyric = new WeakReference<>(lyric);
            lyric.setMaxLines(2);
            lyric.setIncludeFontPadding(false);
            lyric.setEllipsize(TextUtils.TruncateAt.END);
            lyric.setShadowLayer(4 * d, 0, d, 0x66000000);
            lyric.setVisibility(View.INVISIBLE);
            root.addView(lyric, new ViewGroup.LayoutParams(-2, -2));
        }

        int[] at = new int[2], base = new int[2];
        subtitle.getLocationOnScreen(at);
        root.getLocationOnScreen(base);
        float naturalBottom = at[1] - base[1] - subtitle.getTranslationY() + subtitle.getHeight();
        int left = at[0] - base[0];
        // Ở màn hình ngang tên bài nằm ở cột phải, nên không thể lấy lề trái làm lề phải.
        int margin = left > root.getWidth() / 4 ? Math.round(24 * d) : left;
        int width = Math.max(0, root.getWidth() - left - margin);
        if (withLyric) {
            matchTitleFont();
            // Chừa chỗ theo cả bài: có câu nào phải xuống dòng thì chừa 2 dòng, tên bài không bị nhảy.
            if (measuredFor != lines || measuredWidth != width) {
                measuredFor = lines;
                measuredWidth = width;
                rows = 1;
                for (Lyrics.Line line : lines)
                    if (lyric.getPaint().measureText(line.text) > width) rows = 2;
            }
        }
        float lyricSpace = withLyric ? rows * lyric.getLineHeight() + 8 * d : 0f;
        float target = 0f;
        if (open && hidden) target = Math.max(0f, root.getHeight() - 48 * d - lyricSpace - naturalBottom);
        else if (withLyric) target = -lyricSpace;

        long now = SystemClock.uptimeMillis();
        float step = Math.min(1f, Math.min(now - lastFrame, 32) / 110f);
        lastFrame = now;
        if (Math.abs(target - offset) > 0.5f) {
            offset += (target - offset) * step;
            root.postInvalidateOnAnimation();
        } else offset = target;
        if (offset != 0f) unclip(root);
        title.setTranslationY(offset);
        subtitle.setTranslationY(offset);
        moveButtons(a, (ViewGroup) container, root, naturalBottom, d);
        if (offset == 0f) clipAgain();
        managePreview(a);

        if (!withLyric) {
            // Player hiện lại thì dòng lời mờ đi thay vì biến mất đột ngột.
            if (lyric.getVisibility() == View.VISIBLE && lyric.getAlpha() > 0.02f) {
                lyric.setAlpha(Math.max(0f, lyric.getAlpha() - step * 1.5f));
                lyric.setTranslationY(lyricTop);
                root.postInvalidateOnAnimation();
            } else {
                lyric.setVisibility(View.INVISIBLE);
            }
            return;
        }
        float x = at[0] - base[0];
        lyric.setVisibility(View.VISIBLE);
        if (lyric.getMaxWidth() != width) {
            lyric.setMaxWidth(width);
            lyric.setMinWidth(width);
        }
        lyric.setTranslationX(x - lyric.getLeft());
        lyricTop = naturalBottom + offset + LYRIC_GAP_DP * d - lyric.getTop();
        show(lines);
        // Dòng mới trượt nhẹ từ dưới lên và rõ dần.
        float t = Math.min(1f, (now - lineAt) / LINE_ANIM_MS);
        float eased = 1f - (1f - t) * (1f - t);
        lyric.setTranslationY(lyricTop + (1f - eased) * 10 * d);
        lyric.setAlpha(eased);
        if (t < 1f) root.postInvalidateOnAnimation();
        root.postInvalidateDelayed(80);
    }

    private View previewList, previewGradients;

    // Màn hình ngang: ẩn lời xem trước khi chưa mở tab lời; khi mở thì cắt để không đè lên tên bài.
    private void managePreview(Activity a) {
        View decor = a.getWindow().getDecorView();
        View list = CanvasStage.isWide(a) && title.isShown() ? find(a, decor, "lyrics_main_content") : null;
        View gradients = list == null ? null : find(a, decor, "recycler_view_gradients");
        if (previewList != null && previewList != list) {
            previewList.setClipBounds(null);
            previewList.setVisibility(View.VISIBLE);
            if (previewGradients != null) previewGradients.setAlpha(1f);
        }
        previewList = list;
        previewGradients = gradients;
        if (list == null) return;
        View button = find(a, decor, "player_lyrics");
        boolean open = button != null && (button.isSelected() || button.isActivated());
        list.setVisibility(open ? View.VISIBLE : View.INVISIBLE);
        if (gradients != null) gradients.setAlpha(open ? 1f : 0f);
        if (!open) return;
        int[] top = new int[2], name = new int[2];
        list.getLocationOnScreen(top);
        title.getLocationOnScreen(name);
        boolean sameColumn = name[0] < top[0] + list.getWidth() && name[0] + title.getWidth() > top[0];
        int room = name[1] - top[1];
        list.setClipBounds(sameColumn && room > 0 && room < list.getHeight()
            ? new android.graphics.Rect(0, 0, list.getWidth(), room) : null);
    }

    private static WeakReference<View> shownLyric = new WeakReference<>(null);

    static boolean onLyric(float rawX, float rawY) {
        View view = shownLyric.get();
        if (view == null || !view.isShown()) return false;
        int[] at = new int[2];
        view.getLocationOnScreen(at);
        return rawX >= at[0] && rawX < at[0] + view.getWidth() && rawY >= at[1] && rawY < at[1] + view.getHeight();
    }

    private void matchTitleFont() {
        TextView source = textIn(title);
        if (source == null || lyric.getTypeface() == source.getTypeface()) return;
        lyric.setTypeface(source.getTypeface());
        lyric.setLetterSpacing(source.getLetterSpacing());
        lyric.getPaint().setFakeBoldText(source.getPaint().isFakeBoldText());
        lyric.setFontVariationSettings(source.getFontVariationSettings());
        measuredFor = null;
    }

    private static TextView textIn(View view) {
        if (view instanceof TextView) return (TextView) view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                TextView found = textIn(group.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    // Nút yêu thích và tuỳ chọn nằm trong cùng khối "player_action_buttons" với tên bài,
    // nên dời nguyên khối đó thay vì dò từng nút theo vị trí (dễ bỏ sót nút yêu thích).
    private void moveButtons(Activity a, ViewGroup container, ViewGroup root, float titleBottom, float d) {
        if ((buttons.isEmpty() || !buttons.get(0).isAttachedToWindow())
                && SystemClock.uptimeMillis() >= nextSearch) {
            nextSearch = SystemClock.uptimeMillis() + 500;
            buttons.clear();
            View bar = find(a, container, "player_action_buttons");
            if (bar == null) bar = find(a, root, "player_action_buttons");
            if (bar != null) buttons.add(bar);
        }
        if (buttons.isEmpty()) return;
        View bar = buttons.get(0);
        if (offset == 0f) {
            bar.setTranslationY(0f);
            return;
        }
        unclip(bar, root);
        // Đo trực tiếp mỗi khung hình để khớp đúng tâm nút với tâm tiêu đề, không giả định
        // khoảng lệch tự nhiên giữa hai khối bằng với khoảng tiêu đề đã được nâng lên (offset).
        int[] titleAt = new int[2], barAt = new int[2];
        title.getLocationOnScreen(titleAt);
        bar.getLocationOnScreen(barAt);
        float titleCenter = titleAt[1] + title.getHeight() / 2f;
        float barNaturalCenter = barAt[1] - bar.getTranslationY() + bar.getHeight() / 2f;
        bar.setTranslationY(titleCenter - barNaturalCenter);
    }

    // Có mốc từng chữ thì sáng dần theo chữ, không thì sáng cả dòng.
    private void show(List<Lyrics.Line> lines) {
        MediaSession session = PlayerGestures.session.get();
        PlaybackState state = session == null ? null : session.getController().getPlaybackState();
        if (state == null) return;
        long position = state.getPosition();
        if (state.getState() == PlaybackState.STATE_PLAYING)
            position += (long) ((SystemClock.elapsedRealtime() - state.getLastPositionUpdateTime()) * state.getPlaybackSpeed());
        int index = -1;
        while (index + 1 < lines.size() && lines.get(index + 1).time <= position) index++;
        if (index != shownLine) {
            shownLine = index;
            lineAt = SystemClock.uptimeMillis();
        }
        if (index < 0 || lines.get(index).text.isEmpty()) {
            lyric.setText("♪");
            lyric.setTextColor(0x99FFFFFF);
            return;
        }
        Lyrics.Line line = lines.get(index);
        int sung = line.words == null ? line.text.length() : 0;
        if (line.words != null)
            for (long[] word : line.words)
                if (word[0] <= position) sung = Math.max(sung, (int) Math.min(word[1], line.text.length()));
        SpannableString text = new SpannableString(line.text);
        text.setSpan(new ForegroundColorSpan(Color.WHITE), 0, sung, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        lyric.setTextColor(0x80FFFFFF);
        lyric.setText(text);
    }

    private static View find(Activity a, View in, String name) {
        int id = Ids.of(a, name);
        return id == 0 ? null : in.findViewById(id);
    }

    private void unclip(ViewGroup root) {
        unclip(title, root);
        unclip(subtitle, root);
    }

    private void unclip(View view, ViewGroup root) {
        for (ViewParent p = view.getParent(); p instanceof ViewGroup; p = p.getParent()) {
            ViewGroup group = (ViewGroup) p;
            if (!unclipped.containsKey(group)) {
                unclipped.put(group, group.getClipChildren());
                group.setClipChildren(false);
            }
            if (group == root) break;
        }
    }

    private void clipAgain() {
        for (Map.Entry<ViewGroup, Boolean> e : unclipped.entrySet()) e.getKey().setClipChildren(e.getValue());
        unclipped.clear();
    }

    private void reset() {
        if (title != null) title.setTranslationY(0f);
        if (subtitle != null) subtitle.setTranslationY(0f);
        for (View button : buttons) button.setTranslationY(0f);
        buttons.clear();
        clipAgain();
        offset = 0f;
    }
}
