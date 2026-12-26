package app.voidhack.extension.applemusic.canvas;

import android.app.Activity;
import android.view.Gravity;
import android.util.TypedValue;
import android.text.SpannableStringBuilder;
import android.text.Layout;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Build;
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

/** Positions the track title, artist and lyric line. */
final class TitleBlock {
    /** Vertical space between the artist and the lyrics. */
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

    /** Whether the title has moved to make room for lyrics or hidden controls. */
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
        // Only show lyrics when Canvas has hidden the player controls.
        boolean hidden = PlayerGestures.stage != null && PlayerGestures.stage.isHidden();
        boolean withLyric = open && hidden && !lines.isEmpty()
            && CanvasSettings.lyricLine(a);

        if (lyric == null || lyric.getParent() != root) {
            if (lyric != null && lyric.getParent() != null) ((ViewGroup) lyric.getParent()).removeView(lyric);
            lyric = new TextView(a);
            lyric.setTextSize(19);
            lyric.setTypeface(Typeface.DEFAULT_BOLD);
            // Skew the paint so fonts without italics also work.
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
        // In landscape the title may be in the right column, so use a separate right margin.
        int margin = left > root.getWidth() / 4 ? Math.round(24 * d) : left;
        int width = Math.max(0, root.getWidth() - left - margin);
        if (withLyric) {
            matchTitleFont();
            // Reserve two rows for the entire song if any line wraps. This keeps the title still.
            if (measuredFor != lines || measuredWidth != width) {
                measuredFor = lines;
                measuredWidth = width;
                rows = 1;
                for (Lyrics.Line line : lines)
                    if (lyric.getPaint().measureText(line.text) > width) rows = 2;
            }
        }
        // Use the space left by the hidden buttons.
        boolean roomy = open && hidden;
        // Widen short labels in place and use a separate scrolling copy for long labels.
        // The app repeatedly resets the original width, which restarts its marquee.
        boolean longTitle = roomy && !fits(title, width), longSubtitle = roomy && !fits(subtitle, width);
        widen(title, roomy && !longTitle, width);
        widen(subtitle, roomy && !longSubtitle, width);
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
        // Update copies after positioning so they move with the originals.
        titleRun.update(title, root, longTitle && !swiping, width);
        subtitleRun.update(subtitle, root, longSubtitle && !swiping, width);
        if (offset == 0f) clipAgain();
        managePreview(a);

        if (!withLyric) {
            // Fade the lyric out when the controls return.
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
        // Slide the new line up and fade it in.
        float t = Math.min(1f, (now - lineAt) / LINE_ANIM_MS);
        float eased = 1f - (1f - t) * (1f - t);
        lyric.setTranslationY(lyricTop + (1f - eased) * 10 * d);
        lyric.setAlpha(eased);
        if (t < 1f) root.postInvalidateOnAnimation();
        root.postInvalidateDelayed(80);
    }

    private static boolean fits(View view, int width) {
        TextView text = textIn(view);
        return text != null && text.getPaint().measureText(text.getText().toString())
                + text.getCompoundPaddingLeft() + text.getCompoundPaddingRight() <= width;
    }

    private final Run titleRun = new Run(), subtitleRun = new Run();

    /** The swipe overlay draws its own text and takes priority over scrolling copies. */
    boolean swiping;

    void stopRuns() {
        titleRun.stop();
        subtitleRun.stop();
    }

    /**
     * Start scrolling immediately instead of waiting for the system marquee.
     * Hide the original only when the wider copy is ready.
     */
    private static final class Run {
        private static final float DP_PER_SECOND = 30f;
        private static final String GAP = "            ";
        private TextView copy;
        private View hiding;
        private String shown;
        private float stride;
        private long started;

        void update(View view, ViewGroup root, boolean wanted, int width) {
            TextView source = textIn(view);
            // Transition alpha requires Android 10 and preserves the original opacity.
            if (!wanted || source == null || !view.isShown() || source.getHeight() == 0
                    || Build.VERSION.SDK_INT < 29) {
                stop();
                return;
            }
            float density = source.getResources().getDisplayMetrics().density;
            if (copy == null || copy.getParent() != root || hiding != view) {
                stop();
                copy = new TextView(source.getContext());
                copy.setSingleLine(true);
                copy.setHorizontallyScrolling(true);
                copy.setHorizontalFadingEdgeEnabled(true);
                copy.setFadingEdgeLength(Math.round(20 * density));
                copy.setIncludeFontPadding(source.getIncludeFontPadding());
                copy.setPadding(source.getPaddingLeft(), source.getPaddingTop(),
                        source.getPaddingRight(), source.getPaddingBottom());
                copy.setGravity((source.getGravity() & Gravity.VERTICAL_GRAVITY_MASK) | Gravity.LEFT);
                root.addView(copy, new ViewGroup.LayoutParams(width, source.getHeight()));
                hiding = view;
                shown = null;
            }
            String text = source.getText().toString();
            boolean changed = !text.equals(shown);
            if (changed) {
                shown = text;
                started = SystemClock.uptimeMillis();
                copy.setTextSize(TypedValue.COMPLEX_UNIT_PX, source.getTextSize());
                copy.setTypeface(source.getTypeface());
                copy.setLetterSpacing(source.getLetterSpacing());
                copy.getPaint().setFakeBoldText(source.getPaint().isFakeBoldText());
                // Repeat the label for continuous scrolling with a short gap.
                SpannableStringBuilder loop = new SpannableStringBuilder(source.getText()).append(GAP);
                stride = Layout.getDesiredWidth(loop, copy.getPaint());
                copy.setText(loop.append(source.getText()));
            }
            if (copy.getCurrentTextColor() != source.getCurrentTextColor())
                copy.setTextColor(source.getCurrentTextColor());
            // Lay out the copy immediately so it draws on the first frame.
            if (changed || copy.getWidth() != width || copy.getHeight() != source.getHeight()) {
                copy.getLayoutParams().width = width;
                copy.getLayoutParams().height = source.getHeight();
                copy.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(source.getHeight(), View.MeasureSpec.EXACTLY));
                copy.layout(copy.getLeft(), copy.getTop(), copy.getLeft() + width,
                        copy.getTop() + source.getHeight());
            }
            int[] at = new int[2], base = new int[2];
            source.getLocationOnScreen(at);
            root.getLocationOnScreen(base);
            copy.setTranslationX(at[0] - base[0] - copy.getLeft());
            copy.setTranslationY(at[1] - base[1] - copy.getTop());
            copy.setAlpha(view.getAlpha());
            if (stride > 0f)
                copy.setScrollX((int) ((SystemClock.uptimeMillis() - started) * DP_PER_SECOND * density / 1000f % stride));
            view.setTransitionAlpha(copy.getWidth() > 0 && copy.getLayout() != null ? 0f : 1f);
            root.postInvalidateOnAnimation();
        }

        void stop() {
            if (hiding != null && Build.VERSION.SDK_INT >= 29) hiding.setTransitionAlpha(1f);
            hiding = null;
            if (copy != null && copy.getParent() instanceof ViewGroup) ((ViewGroup) copy.getParent()).removeView(copy);
            copy = null;
        }
    }

    private final java.util.Set<View> widened = new java.util.HashSet<>();

    // Override the width set by ConstraintLayout before drawing.
    private void widen(View view, boolean wide, int width) {
        if (wide && view.getWidth() < width && view.getHeight() > 0) {
            view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(view.getHeight(), View.MeasureSpec.EXACTLY));
            view.layout(view.getLeft(), view.getTop(), view.getLeft() + width, view.getBottom());
            widened.add(view);
        } else if (!wide && widened.remove(view)) {
            view.requestLayout();
        }
    }

    private View previewList, previewGradients;

    // Hide the landscape preview until the lyrics tab opens, then clip it above the title.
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

    // Favorites and options share the player_action_buttons container.
    // Move the whole container so neither button is missed.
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
        // Align the centers on every frame because the title and buttons
        // can start at different heights.
        int[] titleAt = new int[2], barAt = new int[2];
        title.getLocationOnScreen(titleAt);
        bar.getLocationOnScreen(barAt);
        float titleCenter = titleAt[1] + title.getHeight() / 2f;
        float barNaturalCenter = barAt[1] - bar.getTranslationY() + bar.getHeight() / 2f;
        bar.setTranslationY(titleCenter - barNaturalCenter);
    }

    // Highlight individual words when timing is available, otherwise highlight the whole line.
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

    void release() {
        reset();
        if (shownLyric.get() == lyric) shownLyric.clear();
        if (lyric != null && lyric.getParent() instanceof ViewGroup) ((ViewGroup) lyric.getParent()).removeView(lyric);
        if (previewList != null) {
            previewList.setClipBounds(null);
            previewList.setVisibility(View.VISIBLE);
        }
        if (previewGradients != null) previewGradients.setAlpha(1f);
        previewList = previewGradients = title = subtitle = lyric = null;
        measuredFor = null;
    }

    private void reset() {
        titleRun.stop();
        subtitleRun.stop();
        for (View view : widened) view.requestLayout();
        widened.clear();
        if (title != null) title.setTranslationY(0f);
        if (subtitle != null) subtitle.setTranslationY(0f);
        for (View button : buttons) button.setTranslationY(0f);
        buttons.clear();
        clipAgain();
        offset = 0f;
    }
}
