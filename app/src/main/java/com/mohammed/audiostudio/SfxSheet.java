package com.mohammed.audiostudio;

import android.app.Activity;
import android.app.Dialog;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.mohammed.audiostudio.audio.PreviewPlayer;
import com.mohammed.audiostudio.audio.SfxStore;
import com.mohammed.audiostudio.dsp.SfxSynth;
import com.mohammed.audiostudio.model.Project;
import com.mohammed.audiostudio.ui.Dialogs;
import com.mohammed.audiostudio.ui.IconButton;
import com.mohammed.audiostudio.ui.Icons;
import com.mohammed.audiostudio.ui.Theme;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;

/** The sound effects library: tap an effect to hear it, tap + to put it at the playhead. */
final class SfxSheet {
    interface Host {
        void insert(SfxStore.Item item);
        void pickFiles();
        void tab(int index);
    }

    static final int MINE = SfxSynth.GROUPS.length;

    private final Activity a;
    private final SfxStore store;
    private final PreviewPlayer preview;
    private final Executor worker;
    private final Host host;
    private final Dialog dialog;
    private final ScrollView scroll;
    private IconButton playingBtn;
    private String playing;
    private int playSerial;

    SfxSheet(Activity a, SfxStore store, PreviewPlayer preview, Executor worker, int open, Host host) {
        this.a = a; this.store = store; this.preview = preview; this.worker = worker; this.host = host;
        dialog = new Dialog(a);
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(Dialogs.note(a, "اضغط على المؤثر تسمعه، و + ينحط عند المؤشر في مسار لحاله."));
        String[] names = java.util.Arrays.copyOf(SfxSynth.GROUPS, MINE + 1);
        names[MINE] = "مؤثراتي";
        scroll = new ScrollView(a);
        box.addView(Dialogs.tabRow(a, names, open, i -> { stop(); fill(i); host.tab(i); }));
        box.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        fill(open);
        dialog.setOnDismissListener(d -> stop());
        Dialogs.showSheet(a, dialog, "مؤثرات صوتية", box, true);
    }

    private void fill(int tab) {
        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        List<SfxStore.Item> items = tab == MINE ? store.mine() : SfxStore.builtins(tab);
        if (tab == MINE) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = Theme.dp(a, 10);
            col.addView(Dialogs.button(a, "+ أضف مؤثر من ملفاتك", false, () -> { dialog.dismiss(); host.pickFiles(); }), lp);
            col.addView(Dialogs.note(a, items.isEmpty()
                    ? "أي مؤثر تضيفه هنا يبقى موجود في كل مشاريعك."
                    : "اضغط مطوّلًا على المؤثر لإعادة التسمية أو الحذف."));
        }
        for (int i = 0; i < items.size(); i += 2) {
            LinearLayout row = new LinearLayout(a);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.addView(card(items.get(i)), cell(true));
            row.addView(i + 1 < items.size() ? card(items.get(i + 1)) : new View(a), cell(false));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Theme.dp(a, 66));
            lp.bottomMargin = Theme.dp(a, 8);
            col.addView(row, lp);
        }
        scroll.removeAllViews();
        scroll.addView(col);
        scroll.scrollTo(0, 0);
    }

    private LinearLayout.LayoutParams cell(boolean first) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        if (first) lp.setMarginEnd(Theme.dp(a, 8));
        return lp;
    }

    private View card(SfxStore.Item it) {
        LinearLayout card = new LinearLayout(a);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        int p = Theme.dp(a, 6);
        card.setPadding(p, p, p, p);
        card.setBackground(Theme.pressable(Theme.rounded(Theme.SURFACE2, Theme.dpf(a, 16)), Theme.dpf(a, 16)));
        IconButton play = new IconButton(a, Icons.PLAY, null).color(Theme.ACCENT2).scale(0.42f);
        play.setClickable(false);
        play.setFocusable(false);
        card.addView(play, new LinearLayout.LayoutParams(Theme.dp(a, 32), Theme.dp(a, 32)));
        LinearLayout texts = new LinearLayout(a);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(Theme.dp(a, 4), 0, 0, 0);
        TextView name = Theme.text(a, it.name, 14, Theme.TEXT, true);
        name.setMaxLines(1);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        texts.addView(name);
        texts.addView(Theme.text(a, String.format(java.util.Locale.US, "%.1f ث", it.length / (double) Project.SAMPLE_RATE), 11.5f, Theme.TEXT2, false));
        card.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        IconButton add = new IconButton(a, Icons.PLUS, null).color(android.graphics.Color.WHITE).background(Theme.ACCENT).scale(0.42f);
        add.setContentDescription("إضافة " + it.name);
        add.setOnClickListener(v -> { dialog.dismiss(); host.insert(it); });
        card.addView(add, new LinearLayout.LayoutParams(Theme.dp(a, 42), Theme.dp(a, 42)));
        card.setContentDescription("اسمع " + it.name);
        card.setOnClickListener(v -> toggle(it, play));
        if (it.builtin == null) card.setOnLongClickListener(v -> { menu(it); return true; });
        return card;
    }

    private void toggle(SfxStore.Item it, IconButton btn) {
        boolean same = it.id.equals(playing);
        stop();
        if (same) return;
        playing = it.id;
        playingBtn = btn;
        btn.icon(Icons.STOP);
        final int serial = ++playSerial;
        worker.execute(() -> {
            float[] x = store.audio(it);
            a.runOnUiThread(() -> {
                if (serial != playSerial || !dialog.isShowing()) return;
                preview.play(x);
                btn.postDelayed(() -> { if (serial == playSerial) stop(); }, x.length * 1000L / Project.SAMPLE_RATE + 150);
            });
        });
    }

    private void stop() {
        playSerial++;
        preview.stop();
        if (playingBtn != null) playingBtn.icon(Icons.PLAY);
        playingBtn = null;
        playing = null;
    }

    private void menu(SfxStore.Item it) {
        stop();
        List<Dialogs.Item> items = new ArrayList<>();
        items.add(new Dialogs.Item(Icons.TRACK, Theme.ACCENT2, "إعادة تسمية", null, () ->
                Dialogs.input(a, "اسم المؤثر", it.name, n -> {
                    try { store.rename(it, n); } catch (Exception e) { Dialogs.message(a, "خطأ", e.getMessage()); }
                    fill(MINE);
                })));
        items.add(new Dialogs.Item(Icons.DELETE, Theme.RED, "حذف من المكتبة", "المشاريع اللي فيها المؤثر ما تتأثر", () ->
                Dialogs.confirm(a, "حذف المؤثر؟", "«" + it.name + "» بينحذف من «مؤثراتي».", "حذف", () -> { store.delete(it); fill(MINE); })));
        Dialogs.sheet(a, it.name, items);
    }
}
