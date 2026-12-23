package org.claudetorrent;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.webkit.MimeTypeMap;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/** The one screen: Search and Downloads, with sheets for details, folders and settings. */
public final class MainActivity extends Activity {
    private static final int PICK_FOLDER = 7, ASK_NOTIFY = 8;
    private static final List<String> BACKUP_KEYS = java.util.Arrays.asList("favourites", "customSources", "sourcesOff", "sourcesRemoved", "trackers", "recent",
            "share", "uploadLimit", "downloadLimit", "wifiOnly", "maxActive", "keepHistory", "dht", "pex", "incoming", "bootResume", "theme");
    private static final String DOT = "  \u00B7  ";
    private static final String[][] TYPES = {{"All", Search.ALL}, {"Video", Search.VIDEO}, {"Audio", Search.AUDIO},
            {"Books", Search.BOOKS}, {"Software", Search.SOFTWARE}};

    interface FolderUse {
        void use(Uri tree);
    }

    private Engine engine;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final List<Ui.Sheet> sheets = new ArrayList<>();
    private FrameLayout root;
    private LinearLayout searchPage, downloadsPage, chips, emptyBox;
    private EditText box;
    private TextView statusLine, sortSwitch, tabSearch, tabDownloads, downloadsEmpty, totalLine;
    private ListView resultList, downloadList;
    private final List<Search.Result> results = new ArrayList<>();
    private final ResultAdapter resultAdapter = new ResultAdapter();
    private final DownloadAdapter downloadAdapter = new DownloadAdapter();
    private final List<Search.Result> allResults = new ArrayList<>();
    private String sourceFilter;
    private TextView filterSwitch;
    private static final int VOICE = 71, BACKUP = 72, RESTORE = 73;
    private int sortMode;
    private android.widget.ImageView boxIcon, speakIcon;
    private TextView strip;
    private final java.util.Set<String> favKeys = new java.util.HashSet<>();
    private String type = Search.ALL, lastQuery = "";
    private boolean searching, refreshQueued, touching;
    private int searchSeq, tab;
    private Ui.Bar sweep;
    private FolderUse pendingFolder;
    private long pendingNeed;
    private Runnable afterNotifyAsk;
    private Runnable sheetTicker;

    // ---------- life cycle ----------

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        engine = Engine.get(this);
        Search.setCustom(customSources());
        Search.REMOVED.clear();
        for (String n : engine.prefs.getString("sourcesRemoved", "").split("\n")) if (!n.isEmpty()) Search.REMOVED.add(n);
        Search.OFF.clear();
        for (String n : engine.prefs.getString("sourcesOff", "").split("\n")) if (!n.isEmpty()) Search.OFF.add(n);
        Tokens.init(this);
        Tokens.theme(wantLight());
        getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Tokens.BLACK));
        getWindow().setStatusBarColor(Tokens.BLACK);
        getWindow().setNavigationBarColor(Tokens.BLACK);
        getWindow().getDecorView().setSystemUiVisibility(Tokens.light
                ? View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR : 0);
        for (Search.Result f : favourites()) favKeys.add(keyOf(f));
        root = new FrameLayout(this);
        root.setBackgroundColor(Tokens.BLACK);
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        FrameLayout pages = new FrameLayout(this);
        buildSearchPage();
        buildDownloadsPage();
        pages.addView(searchPage, new FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH));
        pages.addView(downloadsPage, new FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH));
        column.addView(pages, new LinearLayout.LayoutParams(Ui.MATCH, 0, 1));
        column.addView(buildTabs());
        root.addView(column, new FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH));
        setContentView(root);
        showTab(state != null ? state.getInt("tab") : 0);
        showEmpty(null, false);
        handleIntent(getIntent());
    }

    /** Theme setting: 0 dark, 1 light, 2 follow the phone. */
    private boolean wantLight() {
        int mode = engine.prefs.getInt("theme", 0);
        if (mode == 2) return (getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                != android.content.res.Configuration.UI_MODE_NIGHT_YES;
        return mode == 1;
    }

    @Override public void onConfigurationChanged(android.content.res.Configuration c) {
        super.onConfigurationChanged(c);
        if (wantLight() != Tokens.light) recreate();
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("tab", tab);
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleIntent(intent);
    }

    @Override protected void onResume() {
        super.onResume();
        engine.listener = new Runnable() {
            @Override public void run() {
                refreshDownloads();
            }
        };
        engine.schedule();
        refreshDownloads();
    }

    @Override protected void onPause() {
        super.onPause();
        engine.listener = null;
        engine.saveNow();
    }

    @Override public void onBackPressed() {
        if (!sheets.isEmpty()) {
            sheets.get(sheets.size() - 1).close();
        } else if (tab == 1) {
            showTab(0);
        } else {
            super.onBackPressed();
        }
    }

    private void handleIntent(Intent i) {
        if (i == null) return;
        if (i.hasExtra("tab")) showTab(i.getIntExtra("tab", 0));
        if (Intent.ACTION_SEND.equals(i.getAction())) {
            // Text shared from a browser or another app: use the first magnet link or web address in it.
            String shared = String.valueOf(i.getStringExtra(Intent.EXTRA_TEXT));
            setIntent(new Intent(this, MainActivity.class));
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("magnet:\\?\\S+|https?://\\S+").matcher(shared);
            if (m.find()) {
                showTab(0);
                box.setText(m.group());
                submit(m.group());
            } else {
                toast("No link found in the shared text");
            }
            return;
        }
        final Uri data = i.getData();
        if (data == null || !Intent.ACTION_VIEW.equals(i.getAction())) return;
        setIntent(new Intent(this, MainActivity.class));
        String scheme = String.valueOf(data.getScheme());
        if (scheme.equals("magnet")) {
            openMagnet(data.toString());
        } else if (scheme.equals("http") || scheme.equals("https")) {
            openTorrentUrl(data.toString());
        } else {
            final Ui.Sheet wait = sheet("Opening the torrent file");
            wait.message("Reading the file.");
            wait.show();
            new Thread(new Runnable() {
                @Override public void run() {
                    try (InputStream in = getContentResolver().openInputStream(data)) {
                        final Meta m = Meta.fromTorrent(Tracker.readAll(in, 32 << 20));
                        ui.post(new Runnable() {
                            @Override public void run() {
                                wait.close();
                                torrentSheet(m, null);
                            }
                        });
                    } catch (final Exception e) {
                        failSheet(wait, "This file could not be read as a torrent.");
                    }
                }
            }).start();
        }
    }

    // ---------- building the screens ----------

    private Ui.Sheet sheet(String title) {
        return new Ui.Sheet(this, root, sheets, title);
    }

    private void buildSearchPage() {
        searchPage = new LinearLayout(this);
        searchPage.setOrientation(LinearLayout.VERTICAL);
        searchPage.setPadding(Tokens.dp(16), Tokens.dp(20), Tokens.dp(16), 0);

        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = Ui.serif(this, "Claude Torrent", 28, Tokens.TEXT);
        head.addView(title, new LinearLayout.LayoutParams(0, Ui.WRAP, 1));
        TextView settings = Ui.text(this, "Settings", 14, Tokens.SECONDARY);
        settings.setPadding(Tokens.dp(14), 0, Tokens.dp(4), 0);
        settings.setGravity(Gravity.CENTER);
        settings.setMinHeight(Tokens.dp(48));
        settings.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                settingsSheet();
            }
        });
        head.addView(settings);
        searchPage.addView(head);

        LinearLayout field = new LinearLayout(this);
        field.setGravity(Gravity.CENTER_VERTICAL);
        field.setBackground(Tokens.round(Tokens.BOX, 16, Tokens.BORDER));
        field.setPadding(Tokens.dp(16), 0, Tokens.dp(6), 0);
        box = new EditText(this);
        box.setBackground(null);
        box.setHint("Search, or paste a magnet or .torrent link");
        box.setHintTextColor(Tokens.HINT);
        box.setTextColor(Tokens.TEXT);
        box.setTextSize(16);
        box.setTypeface(Tokens.sans(400));
        box.setSingleLine(true);
        box.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        box.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        box.setPadding(0, 0, 0, 0);
        box.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override public boolean onEditorAction(TextView v, int action, KeyEvent e) {
                if (action == EditorInfo.IME_ACTION_SEARCH || (e != null && e.getKeyCode() == KeyEvent.KEYCODE_ENTER && e.getAction() == KeyEvent.ACTION_DOWN)) {
                    submit(box.getText().toString());
                    return true;
                }
                return false;
            }
        });
        box.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(android.text.Editable s) {
                boxIcon.setImageResource(s.length() == 0 ? R.drawable.ic_paste : R.drawable.ic_close);
                boxIcon.setContentDescription(s.length() == 0 ? "Paste" : "Clear");
                speakIcon.setVisibility(s.length() == 0 ? View.VISIBLE : View.GONE);
            }
        });
        final LinearLayout fieldRef = field;
        box.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override public void onFocusChange(View v, boolean has) {
                fieldRef.setBackground(Tokens.round(Tokens.BOX, 16, has ? Tokens.CLAY_PRESSED : Tokens.BORDER));
            }
        });
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            android.graphics.drawable.GradientDrawable cursor = new android.graphics.drawable.GradientDrawable();
            cursor.setColor(Tokens.CLAY);
            cursor.setSize(Tokens.dp(2), Tokens.dp(20));
            box.setTextCursorDrawable(cursor);
        }
        field.addView(box, new LinearLayout.LayoutParams(0, Tokens.dp(52), 1));
        speakIcon = new android.widget.ImageView(this);
        speakIcon.setImageResource(R.drawable.ic_mic);
        speakIcon.setColorFilter(Tokens.SECONDARY);
        speakIcon.setContentDescription("Speak");
        speakIcon.setScaleType(android.widget.ImageView.ScaleType.CENTER);
        speakIcon.setBackground(Tokens.pressable(0, Tokens.BTN, 12, 0));
        speakIcon.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                Intent i = new Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
                i.putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
                i.putExtra(android.speech.RecognizerIntent.EXTRA_PROMPT, "Say what to search for");
                try {
                    startActivityForResult(i, VOICE);
                } catch (Exception e) {
                    toast("This phone has no voice input app");
                }
            }
        });
        field.addView(speakIcon, new LinearLayout.LayoutParams(Tokens.dp(44), Tokens.dp(44)));
        boxIcon = new android.widget.ImageView(this);
        boxIcon.setImageResource(R.drawable.ic_paste);
        boxIcon.setColorFilter(Tokens.SECONDARY);
        boxIcon.setContentDescription("Paste");
        boxIcon.setScaleType(android.widget.ImageView.ScaleType.CENTER);
        boxIcon.setBackground(Tokens.pressable(0, Tokens.BTN, 12, 0));
        boxIcon.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (box.length() > 0) {
                    box.setText("");
                    box.requestFocus();
                    ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE)).showSoftInput(box, 0);
                    return;
                }
                ClipData clip = ((ClipboardManager) getSystemService(CLIPBOARD_SERVICE)).getPrimaryClip();
                CharSequence t = clip != null && clip.getItemCount() > 0 ? clip.getItemAt(0).coerceToText(MainActivity.this) : null;
                if (t == null || t.toString().trim().isEmpty()) {
                    toast("The clipboard is empty");
                } else {
                    box.setText(t.toString().trim());
                    submit(t.toString());
                }
            }
        });
        field.addView(boxIcon, new LinearLayout.LayoutParams(Tokens.dp(44), Tokens.dp(44)));
        LinearLayout.LayoutParams fl = new LinearLayout.LayoutParams(Ui.MATCH, Ui.WRAP);
        fl.topMargin = Tokens.dp(14);
        searchPage.addView(field, fl);

        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setOverScrollMode(View.OVER_SCROLL_NEVER);
        chips = new LinearLayout(this);
        hs.addView(chips);
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(Ui.MATCH, Ui.WRAP);
        cl.topMargin = Tokens.dp(12);
        searchPage.addView(hs, cl);
        buildChips();

        sweep = new Ui.Bar(this);
        sweep.setVisibility(View.INVISIBLE);
        LinearLayout.LayoutParams wl = new LinearLayout.LayoutParams(Ui.MATCH, Tokens.dp(2));
        wl.setMargins(Tokens.dp(8), Tokens.dp(10), Tokens.dp(8), 0);
        searchPage.addView(sweep, wl);

        LinearLayout statusRow = new LinearLayout(this);
        statusRow.setGravity(Gravity.CENTER_VERTICAL);
        statusLine = Ui.text(this, "", 13, Tokens.MUTED);
        statusLine.setSingleLine(true);
        statusLine.setEllipsize(TextUtils.TruncateAt.END);
        statusRow.addView(statusLine, new LinearLayout.LayoutParams(0, Ui.WRAP, 1));
        filterSwitch = Ui.text(this, "", 13, Tokens.SECONDARY);
        filterSwitch.setPadding(Tokens.dp(12), Tokens.dp(7), Tokens.dp(12), Tokens.dp(7));
        filterSwitch.setBackground(Tokens.pressable(0, Tokens.ELEVATED, 16, Tokens.CHIP_LINE));
        filterSwitch.setVisibility(View.GONE);
        filterSwitch.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                filterSheet();
            }
        });
        statusRow.addView(filterSwitch);
        sortSwitch = Ui.text(this, "", 13, Tokens.SECONDARY);
        sortSwitch.setPadding(Tokens.dp(12), Tokens.dp(7), Tokens.dp(12), Tokens.dp(7));
        sortSwitch.setBackground(Tokens.pressable(0, Tokens.ELEVATED, 16, Tokens.CHIP_LINE));
        sortSwitch.setVisibility(View.GONE);
        LinearLayout.LayoutParams sortLp = new LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP);
        sortLp.leftMargin = Tokens.dp(8);
        sortSwitch.setLayoutParams(sortLp);
        statusRow.setMinimumHeight(Tokens.dp(40));
        sortSwitch.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                sortMode = (sortMode + 1) % Search.SORTS.length;
                v.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK);
                Search.sort(results, sortMode);
                resultAdapter.notifyDataSetChanged();
                resultList.setSelection(0);
                updateStatus();
            }
        });
        statusRow.addView(sortSwitch);
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(Ui.MATCH, Ui.WRAP);
        sl.topMargin = Tokens.dp(2);
        searchPage.addView(statusRow, sl);

        FrameLayout area = new FrameLayout(this);
        resultList = list(resultAdapter);
        resultList.setOnItemClickListener(new android.widget.AdapterView.OnItemClickListener() {
            @Override public void onItemClick(android.widget.AdapterView<?> p, View v, int pos, long id) {
                openResult(results.get(pos));
            }
        });
        resultList.setOnItemLongClickListener(new android.widget.AdapterView.OnItemLongClickListener() {
            @Override public boolean onItemLongClick(android.widget.AdapterView<?> p, View v, int pos, long id) {
                v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                resultActions(results.get(pos), null);
                return true;
            }
        });
        resultList.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override public void onScrollStateChanged(AbsListView v, int s) {
                touching = s != SCROLL_STATE_IDLE;
                if (touching) hideKeyboard();
            }
            @Override public void onScroll(AbsListView v, int a, int b, int c) { }
        });
        area.addView(resultList, new FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH));
        emptyBox = new LinearLayout(this);
        emptyBox.setOrientation(LinearLayout.VERTICAL);
        emptyBox.setPadding(Tokens.dp(8), Tokens.dp(14), Tokens.dp(8), 0);
        area.addView(emptyBox, new FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH));
        searchPage.addView(area, new LinearLayout.LayoutParams(Ui.MATCH, 0, 1));
    }

    private ListView list(BaseAdapter a) {
        ListView l = new ListView(this);
        l.setAdapter(a);
        l.setDivider(new android.graphics.drawable.InsetDrawable(new android.graphics.drawable.ColorDrawable(Tokens.BORDER), Tokens.dp(8), 0, Tokens.dp(8), 0));
        l.setDividerHeight(Math.max(1, Tokens.dp(0.75f)));
        l.setHeaderDividersEnabled(false);
        l.setFooterDividersEnabled(false);
        l.setSelector(new android.graphics.drawable.ColorDrawable(0));
        l.setVerticalScrollBarEnabled(false);
        l.setOverScrollMode(View.OVER_SCROLL_NEVER);
        l.setClipToPadding(false);
        l.setPadding(0, Tokens.dp(4), 0, Tokens.dp(16));
        return l;
    }

    private void buildChips() {
        chips.removeAllViews();
        for (final String[] t : TYPES) {
            chips.addView(Ui.chip(this, t[0], t[1].equals(type), new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (t[1].equals(type)) return;
                    type = t[1];
                    v.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK);
                    buildChips();
                    if (!lastQuery.isEmpty()) search(lastQuery);
                }
            }));
        }
    }

    private void buildDownloadsPage() {
        downloadsPage = new LinearLayout(this);
        downloadsPage.setOrientation(LinearLayout.VERTICAL);
        downloadsPage.setPadding(Tokens.dp(16), Tokens.dp(20), Tokens.dp(16), 0);
        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(Ui.serif(this, "Downloads", 28, Tokens.TEXT), new LinearLayout.LayoutParams(0, Ui.WRAP, 1));
        TextView manage = Ui.text(this, "Manage", 14, Tokens.SECONDARY);
        manage.setPadding(Tokens.dp(14), 0, Tokens.dp(4), 0);
        manage.setGravity(Gravity.CENTER);
        manage.setMinHeight(Tokens.dp(48));
        manage.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                manageSheet();
            }
        });
        head.addView(manage);
        downloadsPage.addView(head);
        totalLine = Ui.text(this, "", 13, Tokens.MUTED);
        totalLine.setFontFeatureSettings("tnum");
        totalLine.setPadding(0, Tokens.dp(6), 0, 0);
        downloadsPage.addView(totalLine);
        FrameLayout area = new FrameLayout(this);
        downloadList = list(downloadAdapter);
        downloadList.setPadding(0, Tokens.dp(12), 0, Tokens.dp(16));
        downloadList.setOnItemClickListener(new android.widget.AdapterView.OnItemClickListener() {
            @Override public void onItemClick(android.widget.AdapterView<?> p, View v, int pos, long id) {
                downloadSheet(engine.items.get(pos), true);
            }
        });
        downloadList.setOnItemLongClickListener(new android.widget.AdapterView.OnItemLongClickListener() {
            @Override public boolean onItemLongClick(android.widget.AdapterView<?> p, View v, int pos, long id) {
                v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                downloadSheet(engine.items.get(pos), false);
                return true;
            }
        });
        area.addView(downloadList, new FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH));
        downloadsEmpty = Ui.text(this, "Nothing is downloading.\nFind something under Search, then press Download.", 15, Tokens.SECONDARY);
        downloadsEmpty.setLineSpacing(0, 1.4f);
        downloadsEmpty.setPadding(Tokens.dp(8), Tokens.dp(28), Tokens.dp(8), 0);
        area.addView(downloadsEmpty, new FrameLayout.LayoutParams(Ui.MATCH, Ui.WRAP));
        downloadsPage.addView(area, new LinearLayout.LayoutParams(Ui.MATCH, 0, 1));
    }

    private View buildTabs() {
        LinearLayout bar = new LinearLayout(this);
        bar.setBackgroundColor(Tokens.BLACK);
        bar.setPadding(Tokens.dp(16), Tokens.dp(8), Tokens.dp(16), Tokens.dp(12));
        LinearLayout pill = new LinearLayout(this);
        pill.setBackground(Tokens.round(Tokens.CARD, 28, Tokens.BORDER));
        pill.setPadding(Tokens.dp(4), Tokens.dp(4), Tokens.dp(4), Tokens.dp(4));
        tabSearch = tabButton("Search", 0);
        tabDownloads = tabButton("Downloads", 1);
        pill.addView(tabSearch, new LinearLayout.LayoutParams(0, Tokens.dp(48), 1));
        pill.addView(tabDownloads, new LinearLayout.LayoutParams(0, Tokens.dp(48), 1));
        bar.addView(pill, new LinearLayout.LayoutParams(Ui.MATCH, Ui.WRAP));
        return bar;
    }

    private TextView tabButton(String s, final int index) {
        TextView t = Ui.text(this, s, 15, Tokens.SECONDARY);
        t.setGravity(Gravity.CENTER);
        t.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (tab != index) v.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK);
                showTab(index);
            }
        });
        return t;
    }

    private void showTab(int index) {
        tab = index;
        searchPage.setVisibility(index == 0 ? View.VISIBLE : View.GONE);
        downloadsPage.setVisibility(index == 1 ? View.VISIBLE : View.GONE);
        styleTab(tabSearch, index == 0);
        styleTab(tabDownloads, index == 1);
        if (index == 1) hideKeyboard();
        refreshDownloads();
    }

    private void styleTab(TextView t, boolean on) {
        t.setTextColor(on ? Tokens.TEXT : Tokens.SECONDARY);
        t.setTypeface(Tokens.sans(on ? 500 : 400));
        t.setBackground(on ? Tokens.round(Tokens.ELEVATED, 24, 0) : null);
    }

    private void hideKeyboard() {
        ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(box.getWindowToken(), 0);
        box.clearFocus();
    }

    /** A short message in a strip above the bottom bar, in the app's own colours. */
    private void toast(String s) {
        if (strip == null) {
            strip = Ui.text(this, "", 14, Tokens.TEXT);
            strip.setBackground(Tokens.round(Tokens.BTN, 14, Tokens.CHIP_LINE));
            strip.setPadding(Tokens.dp(16), Tokens.dp(13), Tokens.dp(16), Tokens.dp(13));
            strip.setElevation(Tokens.dp(8));
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(Ui.MATCH, Ui.WRAP);
            lp.gravity = Gravity.BOTTOM;
            lp.setMargins(Tokens.dp(16), 0, Tokens.dp(16), Tokens.dp(96));
            root.addView(strip, lp);
        }
        strip.setText(s);
        strip.bringToFront();
        strip.animate().cancel();
        strip.setVisibility(View.VISIBLE);
        strip.setAlpha(0);
        strip.animate().alpha(1).setDuration(150).start();
        ui.removeCallbacks(hideStrip);
        ui.postDelayed(hideStrip, 2800);
    }

    private final Runnable hideStrip = new Runnable() {
        @Override public void run() {
            if (strip == null) return;
            strip.animate().alpha(0).setDuration(200).withEndAction(new Runnable() {
                @Override public void run() {
                    strip.setVisibility(View.GONE);
                }
            }).start();
        }
    };

    // ---------- search ----------

    private void submit(String raw) {
        String s = raw.trim();
        if (s.isEmpty()) return;
        hideKeyboard();
        String lower = s.toLowerCase();
        if (lower.startsWith("magnet:")) {
            openMagnet(s);
        } else if (s.matches("[0-9a-fA-F]{40}") || s.matches("[A-Za-z2-7]{32}")) {
            openMagnet("magnet:?xt=urn:btih:" + s);
        } else if (lower.startsWith("http://") || lower.startsWith("https://")) {
            s = s.replace(" ", "%20");
            if (lower.contains(".torrent")) openTorrentUrl(s); else directSheet(linkResult(s));
        } else {
            search(s);
        }
    }

    private Search.Result linkResult(String url) {
        Search.Result r = new Search.Result();
        String path = Uri.parse(url).getLastPathSegment();
        r.title = path == null || path.isEmpty() ? String.valueOf(Uri.parse(url).getHost()) : path;
        r.fileName = Download.cleanName(r.title);
        r.detail = url;
        r.source = "Pasted link";
        r.directUrl = url;
        r.checked = true;
        return r;
    }

    private void search(final String q) {
        lastQuery = q;
        final int seq = ++searchSeq;
        searching = true;
        results.clear();
        allResults.clear();
        sourceFilter = null;
        resultAdapter.notifyDataSetChanged();
        emptyBox.removeAllViews();
        emptyBox.setVisibility(View.VISIBLE);
        emptyBox.addView(new Ui.Skeleton(this), new LinearLayout.LayoutParams(Ui.MATCH, Ui.MATCH));
        updateStatus();
        rememberSearch(q);
        final String t = type;
        new Thread(new Runnable() {
            @Override public void run() {
                final Search.Outcome o = Search.run(q, t);
                engine.saveSources();
                ui.post(new Runnable() {
                    @Override public void run() {
                        if (seq != searchSeq) return;
                        searching = false;
                        allResults.addAll(o.results);
                        applyFilter();
                        resultList.setSelection(0);
                        if (results.isEmpty()) {
                            if (o.offline) showEmpty("No connection. Check the network and try again.", true);
                            else if (o.timedOut && o.answered == 0) showEmpty("The search took too long. The sources did not answer in time.", true);
                            else if (o.answered == 0 && o.asked > 0) showEmpty("The sources could not be reached. Check the connection and try again.", true);
                            else if (o.asked == 0) showEmpty("Every source for this filter is switched off or resting. Check them under Settings, Sources.", true);
                            else if (o.answered < o.asked) showEmpty("Nothing found for \"" + q + "\". Only " + o.answered + " of " + o.asked + " sources answered.", true);
                            else showEmpty("Nothing found for \"" + q + "\".", true);
                        } else {
                            emptyBox.removeAllViews();
                            emptyBox.setVisibility(View.GONE);
                        }
                        statusLine.setTag(o.answered + " of " + o.asked);
                        updateStatus();
                        for (final Search.Result r : o.results) {
                            Search.enrich(r, new Runnable() {
                                @Override public void run() {
                                    queueRefresh(seq);
                                }
                            });
                        }
                    }
                });
            }
        }).start();
    }

    /** Numbers arrive row by row; the list is refreshed at most three times a second. */
    private void queueRefresh(final int seq) {
        if (refreshQueued) return;
        refreshQueued = true;
        ui.postDelayed(new Runnable() {
            @Override public void run() {
                refreshQueued = false;
                if (seq != searchSeq) return;
                // Rows only change places while the list rests at the top, so nothing jumps under a finger.
                if (!touching && resultList.getFirstVisiblePosition() == 0) Search.sort(results, sortMode);
                resultAdapter.notifyDataSetChanged();
            }
        }, 320);
    }

    private void updateStatus() {
        sweep.sweep(searching);
        sweep.setVisibility(searching ? View.VISIBLE : View.INVISIBLE);
        if (searching) {
            statusLine.setText("Searching");
        } else if (results.isEmpty()) {
            statusLine.setText("");
        } else {
            statusLine.setText(sourceFilter != null ? results.size() + " from " + sourceFilter
                    : results.size() + " results from " + statusLine.getTag() + " sources");
        }
        boolean rows = !searching && !results.isEmpty();
        sortSwitch.setText(Search.SORTS[sortMode]);
        sortSwitch.setVisibility(rows ? View.VISIBLE : View.GONE);
        filterSwitch.setText(sourceFilter == null ? "Filter" : "Filtered");
        filterSwitch.setTextColor(sourceFilter == null ? Tokens.SECONDARY : Tokens.CLAY);
        filterSwitch.setVisibility(!searching && sourcesInResults().size() > 1 ? View.VISIBLE : View.GONE);
    }

    private void rememberSearch(String q) {
        if (!engine.prefs.getBoolean("keepHistory", true)) return;
        List<String> list = recentSearches();
        list.remove(q);
        list.add(0, q);
        while (list.size() > 8) list.remove(list.size() - 1);
        engine.prefs.edit().putString("recent", TextUtils.join("\n", list)).apply();
    }

    private List<String> recentSearches() {
        List<String> out = new ArrayList<>();
        for (String s : engine.prefs.getString("recent", "").split("\n")) if (!s.trim().isEmpty()) out.add(s);
        return out;
    }

    /** The space under the search box when there are no rows: the welcome text, or one plain line and Try again. */
    private void showEmpty(String message, boolean retry) {
        emptyBox.removeAllViews();
        emptyBox.setVisibility(View.VISIBLE);
        if (message == null) {
            emptyBox.addView(Ui.serif(this, "Free films, music, books and software.", 20, Tokens.NAME));
            TextView hint = Ui.text(this, "Type a search, or paste a magnet link or a .torrent link in the box above.", 15, Tokens.SECONDARY);
            hint.setLineSpacing(0, 1.4f);
            hint.setPadding(0, Tokens.dp(10), 0, 0);
            emptyBox.addView(hint);
            int favs = favourites().size();
            if (favs > 0) {
                LinearLayout fr = Ui.row(this, "Favourites", null, String.valueOf(favs), new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        favouritesSheet();
                    }
                });
                fr.setPadding(0, Tokens.dp(10), 0, Tokens.dp(10));
                LinearLayout.LayoutParams frl = new LinearLayout.LayoutParams(Ui.MATCH, Ui.WRAP);
                frl.topMargin = Tokens.dp(18);
                emptyBox.addView(fr, frl);
            }
            List<String> recent = recentSearches();
            if (!recent.isEmpty()) {
                LinearLayout lr = new LinearLayout(this);
                lr.setGravity(Gravity.CENTER_VERTICAL);
                lr.setPadding(0, Tokens.dp(favs > 0 ? 10 : 28), 0, Tokens.dp(4));
                lr.addView(Ui.label(this, "Recent"), new LinearLayout.LayoutParams(0, Ui.WRAP, 1));
                TextView clear = Ui.text(this, "Clear", 13, Tokens.SECONDARY);
                clear.setPadding(Tokens.dp(16), Tokens.dp(10), 0, Tokens.dp(10));
                clear.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        engine.prefs.edit().remove("recent").apply();
                        showEmpty(null, false);
                    }
                });
                lr.addView(clear);
                emptyBox.addView(lr);
                for (final String q : recent) {
                    TextView r = Ui.text(this, q, 16, Tokens.NAME);
                    r.setPadding(0, Tokens.dp(13), 0, Tokens.dp(13));
                    r.setSingleLine(true);
                    r.setEllipsize(TextUtils.TruncateAt.END);
                    r.setOnClickListener(new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            box.setText(q);
                            submit(q);
                        }
                    });
                    emptyBox.addView(r);
                }
            }
            return;
        }
        TextView m = Ui.text(this, message, 15, Tokens.SECONDARY);
        m.setLineSpacing(0, 1.4f);
        emptyBox.addView(m);
        if (retry) {
            TextView again = Ui.text(this, "Try again", 15, Tokens.CLAY);
            again.setTypeface(Tokens.sans(500));
            again.setPadding(0, Tokens.dp(16), Tokens.dp(24), Tokens.dp(16));
            again.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    search(lastQuery);
                }
            });
            emptyBox.addView(again, new LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP));
        }
    }

    // ---------- filter, favourites and result actions ----------

    private List<String> sourcesInResults() {
        List<String> out = new ArrayList<>();
        for (Search.Result r : allResults) if (!out.contains(r.source)) out.add(r.source);
        return out;
    }

    private void applyFilter() {
        results.clear();
        for (Search.Result r : allResults) if (sourceFilter == null || sourceFilter.equals(r.source)) results.add(r);
        Search.sort(results, sortMode);
        resultAdapter.notifyDataSetChanged();
        resultList.setSelection(0);
    }

    private void filterSheet() {
        final Ui.Sheet s = sheet("Show results from");
        List<String> names = new ArrayList<>();
        names.add(null);
        names.addAll(sourcesInResults());
        for (final String n : names) {
            int count = 0;
            for (Search.Result r : allResults) if (n == null || n.equals(r.source)) count++;
            boolean on = n == null ? sourceFilter == null : n.equals(sourceFilter);
            LinearLayout row = Ui.row(this, n == null ? "All sources" : n, null, String.valueOf(count), new View.OnClickListener() {
                @Override public void onClick(View v) {
                    s.close();
                    sourceFilter = n;
                    applyFilter();
                    updateStatus();
                }
            });
            if (on) ((TextView) row.findViewWithTag("value")).setTextColor(Tokens.CLAY);
            s.add(row);
        }
        s.show();
    }

    private static String linkOf(Search.Result r) {
        return r.magnet != null ? r.magnet : r.torrentUrl != null ? r.torrentUrl : r.directUrl;
    }

    private static String keyOf(Search.Result r) {
        String l = linkOf(r);
        return l != null ? l : r.resolve != null ? r.source + ":" + r.resolve : r.source + ":" + r.title;
    }

    private List<Search.Result> favourites() {
        List<Search.Result> out = new ArrayList<>();
        try {
            org.json.JSONArray arr = new org.json.JSONArray(engine.prefs.getString("favourites", "[]"));
            for (int i = 0; i < arr.length(); i++) {
                org.json.JSONObject o = arr.getJSONObject(i);
                Search.Result r = new Search.Result();
                r.title = o.optString("title");
                r.detail = o.has("detail") ? o.getString("detail") : null;
                r.source = o.optString("source");
                r.type = o.optString("type", Search.ALL);
                r.size = o.optLong("size", -1);
                r.downloads = o.optLong("downloads", -1);
                r.torrentUrl = o.has("torrentUrl") ? o.getString("torrentUrl") : null;
                r.magnet = o.has("magnet") ? o.getString("magnet") : null;
                r.directUrl = o.has("directUrl") ? o.getString("directUrl") : null;
                r.fileName = o.has("fileName") ? o.getString("fileName") : null;
                r.resolve = o.has("resolve") ? o.getString("resolve") : null;
                out.add(r);
            }
        } catch (Exception e) {
            // A damaged list reads as empty.
        }
        return out;
    }

    private void saveFavourites(List<Search.Result> list) {
        org.json.JSONArray arr = new org.json.JSONArray();
        try {
            for (Search.Result r : list) {
                org.json.JSONObject o = new org.json.JSONObject();
                o.put("title", r.title).put("source", r.source).put("type", r.type).put("size", r.size).put("downloads", r.downloads);
                o.putOpt("detail", r.detail).putOpt("torrentUrl", r.torrentUrl).putOpt("magnet", r.magnet);
                o.putOpt("directUrl", r.resolve != null ? null : r.directUrl).putOpt("fileName", r.fileName).putOpt("resolve", r.resolve);
                arr.put(o);
            }
        } catch (Exception e) {
            return;
        }
        engine.prefs.edit().putString("favourites", arr.toString()).apply();
    }

    private boolean isFavourite(Search.Result r) {
        for (Search.Result f : favourites()) if (keyOf(f).equals(keyOf(r))) return true;
        return false;
    }

    private void setFavourite(Search.Result r, boolean on) {
        List<Search.Result> list = favourites();
        for (int i = list.size() - 1; i >= 0; i--) if (keyOf(list.get(i)).equals(keyOf(r))) list.remove(i);
        if (on) list.add(0, r);
        saveFavourites(list);
        favKeys.clear();
        for (Search.Result f : list) favKeys.add(keyOf(f));
        resultAdapter.notifyDataSetChanged();
        toast(on ? "Added to favourites" : "Removed from favourites");
        if (results.isEmpty() && !searching && emptyBox.getVisibility() == View.VISIBLE && lastQuery.isEmpty()) showEmpty(null, false);
    }

    /** Long-press menu for one result. after runs when the favourite state changes. */
    private void resultActions(final Search.Result r, final Runnable after) {
        final Ui.Sheet s = sheet(r.title);
        s.message(facts(r));
        final boolean fav = isFavourite(r);
        s.add(Ui.row(this, fav ? "Remove from favourites" : "Add to favourites", null, null, new View.OnClickListener() {
            @Override public void onClick(View v) {
                s.close();
                setFavourite(r, !fav);
                if (after != null) after.run();
            }
        }));
        final String link = linkOf(r);
        if (link != null) {
            s.add(Ui.row(this, "Copy link", null, null, new View.OnClickListener() {
                @Override public void onClick(View v) {
                    s.close();
                    ((ClipboardManager) getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("link", link));
                    toast("Link copied");
                }
            }));
            s.add(Ui.row(this, "Share link", null, null, new View.OnClickListener() {
                @Override public void onClick(View v) {
                    s.close();
                    Intent i = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, link);
                    try {
                        startActivity(Intent.createChooser(i, null));
                    } catch (Exception e) {
                        toast("No app can share this");
                    }
                }
            }));
            s.add(Ui.row(this, link.startsWith("magnet:") ? "Open in another torrent app" : "Open in the browser", null, null, new View.OnClickListener() {
                @Override public void onClick(View v) {
                    s.close();
                    try {
                        startActivity(Intent.createChooser(new Intent(Intent.ACTION_VIEW, Uri.parse(link)), null));
                    } catch (Exception e) {
                        toast("No app can open this");
                    }
                }
            }));
        }
        s.show();
    }

    private void favouritesSheet() {
        final Ui.Sheet s = sheet("Favourites");
        final LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        s.add(box);
        final Runnable[] fill = new Runnable[1];
        fill[0] = new Runnable() {
            @Override public void run() {
                box.removeAllViews();
                List<Search.Result> list = favourites();
                if (list.isEmpty()) {
                    box.addView(Ui.text(MainActivity.this, "No favourites yet. Long-press a search result to add one.", 15, Tokens.SECONDARY));
                    return;
                }
                for (final Search.Result r : list) {
                    LinearLayout row = Ui.row(MainActivity.this, r.title, (r.size > 0 ? Tokens.size(r.size) + DOT : "") + r.source, null, new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            s.close();
                            openResult(r);
                        }
                    });
                    row.setOnLongClickListener(new View.OnLongClickListener() {
                        @Override public boolean onLongClick(View v) {
                            resultActions(r, fill[0]);
                            return true;
                        }
                    });
                    box.addView(row);
                }
                box.addView(Ui.button(MainActivity.this, "Delete all favourites", false, new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        saveFavourites(new ArrayList<Search.Result>());
                        favKeys.clear();
                        resultAdapter.notifyDataSetChanged();
                        fill[0].run();
                    }
                }));
            }
        };
        fill[0].run();
        s.show();
    }

    static int healthColour(String label) {
        switch (label) {
            case "Healthy": case "Direct": case "Web seed": return Tokens.SAGE;
            case "Fair": case "Weak": return Tokens.KRAFT;
            case "Dead": return Tokens.RED;
            default: return Tokens.MUTED;
        }
    }

    private static String facts(Search.Result r) {
        StringBuilder sb = new StringBuilder();
        String kind = Search.VIDEO.equals(r.type) ? "Film" : Search.AUDIO.equals(r.type) ? "Audio" : Search.BOOKS.equals(r.type) ? "Book"
                : Search.SOFTWARE.equals(r.type) ? (r.fileName != null && r.fileName.endsWith(".apk") ? "App" : "Software") : null;
        if (kind != null) sb.append(kind);
        if (r.size > 0) sb.append(sb.length() > 0 ? DOT : "").append(Tokens.size(r.size));
        if (!r.isDirect()) {
            if (r.seeds >= 0) sb.append(sb.length() > 0 ? DOT : "").append(r.seeds).append(r.seeds == 1 ? " seed" : " seeds");
            if (r.peers >= 0) sb.append(sb.length() > 0 ? DOT : "").append(r.peers).append(r.peers == 1 ? " peer" : " peers");
        }
        if (r.downloads > 0) sb.append(sb.length() > 0 ? DOT : "").append(Tokens.count(r.downloads)).append(" downloads");
        sb.append(sb.length() > 0 ? DOT : "").append(r.source);
        return sb.toString();
    }

    private final class ResultAdapter extends BaseAdapter {
        @Override public int getCount() { return results.size(); }
        @Override public Object getItem(int i) { return results.get(i); }
        @Override public long getItemId(int i) { return i; }

        @Override public View getView(int i, View v, ViewGroup parent) {
            Context c = MainActivity.this;
            LinearLayout row = (LinearLayout) v;
            if (row == null) {
                row = new LinearLayout(c);
                row.setOrientation(LinearLayout.VERTICAL);
                row.setPadding(Tokens.dp(8), Tokens.dp(14), Tokens.dp(8), Tokens.dp(14));
                row.setBackground(Tokens.pressable(0, Tokens.CARD, 14, 0));
                TextView title = Ui.serif(c, "", 17, Tokens.NAME);
                title.setMaxLines(2);
                title.setEllipsize(TextUtils.TruncateAt.END);
                row.addView(title);
                TextView detail = Ui.text(c, "", 13, Tokens.MUTED);
                detail.setSingleLine(true);
                detail.setEllipsize(TextUtils.TruncateAt.END);
                detail.setPadding(0, Tokens.dp(5), 0, 0);
                row.addView(detail);
                LinearLayout line = new LinearLayout(c);
                line.setGravity(Gravity.CENTER_VERTICAL);
                line.setPadding(0, Tokens.dp(7), 0, 0);
                TextView facts = Ui.text(c, "", 13, Tokens.SECONDARY);
                facts.setFontFeatureSettings("tnum");
                facts.setSingleLine(true);
                facts.setEllipsize(TextUtils.TruncateAt.END);
                line.addView(facts, new LinearLayout.LayoutParams(0, Ui.WRAP, 1));
                Ui.Dot dot = new Ui.Dot(c);
                LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(Tokens.dp(7), Tokens.dp(7));
                dl.leftMargin = Tokens.dp(10);
                dl.rightMargin = Tokens.dp(6);
                line.addView(dot, dl);
                line.addView(Ui.text(c, "", 13, Tokens.SECONDARY));
                row.addView(line);
            }
            Search.Result r = results.get(i);
            if (favKeys.contains(keyOf(r))) {
                android.text.SpannableString marked = new android.text.SpannableString(r.title + "  \u25CF");
                marked.setSpan(new android.text.style.ForegroundColorSpan(Tokens.CLAY), marked.length() - 1, marked.length(), 0);
                marked.setSpan(new android.text.style.RelativeSizeSpan(0.55f), marked.length() - 1, marked.length(), 0);
                ((TextView) row.getChildAt(0)).setText(marked);
            } else {
                ((TextView) row.getChildAt(0)).setText(r.title);
            }
            TextView detail = (TextView) row.getChildAt(1);
            detail.setText(r.detail == null ? "" : r.detail);
            detail.setVisibility(r.detail == null || r.detail.isEmpty() ? View.GONE : View.VISIBLE);
            LinearLayout line = (LinearLayout) row.getChildAt(2);
            ((TextView) line.getChildAt(0)).setText(facts(r));
            String label = Search.label(r);
            int colour = healthColour(label);
            ((Ui.Dot) line.getChildAt(1)).set(colour);
            TextView lt = (TextView) line.getChildAt(2);
            lt.setText(label);
            lt.setTextColor(colour == Tokens.MUTED ? Tokens.MUTED : Tokens.SECONDARY);
            return row;
        }
    }

    // ---------- opening things ----------

    private void failSheet(final Ui.Sheet wait, final String message) {
        ui.post(new Runnable() {
            @Override public void run() {
                if (!wait.isOpen()) return;
                wait.close();
                Ui.Sheet s = sheet("That did not work");
                s.message(message);
                s.show();
            }
        });
    }

    private void openResult(final Search.Result r) {
        hideKeyboard();
        if (r.isDirect()) {
            directSheet(r);
        } else if (r.magnet != null) {
            openMagnet(r.magnet);
        } else if (r.meta != null) {
            torrentSheet(r.meta, r);
        } else {
            final Ui.Sheet wait = sheet(r.title);
            wait.message("Fetching the file list.");
            wait.show();
            new Thread(new Runnable() {
                @Override public void run() {
                    try {
                        final Meta m = Meta.fromTorrent(Search.fetch(r.torrentUrl, 32 << 20, 20000, Search.DAY));
                        r.meta = m;
                        ui.post(new Runnable() {
                            @Override public void run() {
                                if (!wait.isOpen()) return;
                                wait.close();
                                torrentSheet(m, r);
                            }
                        });
                    } catch (Exception e) {
                        failSheet(wait, "The torrent file could not be fetched. " + Search.plain(e) + ".");
                    }
                }
            }).start();
        }
    }

    private void openTorrentUrl(final String url) {
        final Ui.Sheet wait = sheet("Opening the link");
        wait.message("Fetching the torrent file.");
        wait.show();
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    final Meta m = Meta.fromTorrent(Search.fetch(url, 32 << 20, 20000, 0));
                    ui.post(new Runnable() {
                        @Override public void run() {
                            if (!wait.isOpen()) return;
                            wait.close();
                            torrentSheet(m, null);
                        }
                    });
                } catch (Exception e) {
                    failSheet(wait, "This link did not give a torrent file. " + Search.plain(e) + ".");
                }
            }
        }).start();
    }

    private void openMagnet(String uri) {
        final Magnet mg;
        try {
            mg = Magnet.parse(uri);
        } catch (Exception e) {
            Ui.Sheet s = sheet("That did not work");
            s.message(e.getMessage() + ".");
            s.show();
            return;
        }
        Engine.Item have = engine.find(mg.infoHash);
        if (have != null) {
            showTab(1);
            downloadSheet(have, true);
            return;
        }
        final Download probe = new Download(mg);
        probe.metaOnly = true;
        final Ui.Sheet wait = sheet(mg.name != null ? mg.name : "Magnet link");
        final TextView msg = wait.message("Fetching metadata from peers.");
        final Runnable poll = new Runnable() {
            int seconds;

            @Override public void run() {
                if (!wait.isOpen()) return;
                if (probe.meta != null) {
                    wait.close();
                    torrentSheet(probe.meta, null);
                    return;
                }
                seconds++;
                int peers = probe.connectedPeers();
                String line = "Fetching metadata from peers.\n" + peers + (peers == 1 ? " peer" : " peers") + " connected, " + probe.trackerCount() + " trackers asked.";
                if (seconds > 90 && peers == 0) line += "\nNo peers have answered yet. The link may have no one sharing it now.";
                msg.setText(line);
                ui.postDelayed(this, 500);
            }
        };
        wait.onClose = new Runnable() {
            @Override public void run() {
                probe.stop(Download.PAUSED);
            }
        };
        wait.add(Ui.button(this, "Cancel", false, new View.OnClickListener() {
            @Override public void onClick(View v) {
                wait.close();
            }
        }));
        wait.show();
        probe.start();
        ui.post(poll);
    }

    // ---------- detail sheets ----------

    private void torrentSheet(final Meta meta, Search.Result fromSearch) {
        Engine.Item have = engine.find(meta.infoHash);
        if (have != null) {
            showTab(1);
            downloadSheet(have, true);
            return;
        }
        final Search.Result r = fromSearch != null ? fromSearch : new Search.Result();
        if (fromSearch == null) {
            r.title = meta.name;
            r.torrentUrl = "";
            r.source = "Pasted link";
            r.meta = meta;
            r.size = meta.totalSize;
        }
        final Ui.Sheet s = sheet(meta.name);
        final TextView facts = Ui.text(this, "", 14, Tokens.SECONDARY);
        facts.setLineSpacing(0, 1.45f);
        facts.setPadding(Tokens.dp(8), 0, Tokens.dp(8), Tokens.dp(4));
        s.add(facts);
        final boolean[] selected = new boolean[meta.files.size()];
        java.util.Arrays.fill(selected, true);
        final TextView download = Ui.button(this, "Download", true, null);
        final Runnable describe = new Runnable() {
            @Override public void run() {
                String label = Search.label(r);
                StringBuilder sb = new StringBuilder();
                sb.append(Tokens.size(meta.totalSize)).append(DOT).append(label);
                sb.append('\n');
                if (r.seeds >= 0) {
                    sb.append(r.seeds).append(r.seeds == 1 ? " seed" : " seeds");
                    if (r.peers >= 0) sb.append(DOT).append(r.peers).append(r.peers == 1 ? " peer" : " peers");
                } else {
                    sb.append(r.checked ? "No tracker reported seeds or peers" : "Asking trackers for seeds and peers");
                }
                int nt = meta.trackers.size();
                sb.append('\n').append(nt == 0 ? "No trackers" : nt == 1 ? "1 tracker" : nt + " trackers");
                if (!meta.webSeeds.isEmpty()) sb.append(DOT).append(r.webSeed ? "web seed working" : "web seed listed");
                sb.append(DOT).append(meta.files.size()).append(meta.files.size() == 1 ? " file" : " files");
                facts.setText(sb);
                long need = 0;
                int n = 0;
                for (int i = 0; i < selected.length; i++) {
                    if (selected[i] && !meta.files.get(i).pad) {
                        need += meta.files.get(i).length;
                        n++;
                    }
                }
                download.setText(n == 0 ? "Tick at least one file" : "Download" + DOT + Tokens.size(need));
                download.setAlpha(n == 0 ? 0.45f : 1f);
                download.setTag(need);
            }
        };
        describe.run();
        if (fromSearch == null || !r.checked) {
            // Health for a pasted link: ask its trackers, and test its web seed.
            new Thread(new Runnable() {
                @Override public void run() {
                    for (String w : meta.webSeeds) {
                        if (WebSeed.probe(meta, w, 6000)) {
                            r.webSeed = true;
                            break;
                        }
                    }
                    ui.post(describe);
                    List<String> tr = new ArrayList<>(meta.trackers);
                    if (tr.isEmpty() && !meta.isPrivate) java.util.Collections.addAll(tr, Trackers.current);
                    Search.trackerHealth(meta.infoHash, tr, new Search.HealthSink() {
                        @Override public void got(int seeds, int peers) {
                            if (seeds > r.seeds) r.seeds = seeds;
                            if (peers > r.peers) r.peers = peers;
                            ui.post(describe);
                        }
                    });
                    r.checked = true;
                    ui.post(describe);
                }
            }).start();
        }

        int real = 0;
        for (Meta.FileEntry f : meta.files) if (!f.pad) real++;
        if (real > 1) {
            LinearLayout head = new LinearLayout(this);
            head.setGravity(Gravity.CENTER_VERTICAL);
            head.addView(Ui.label(this, "Files"), new LinearLayout.LayoutParams(0, Ui.WRAP, 1));
            final List<CheckBox> boxes = new ArrayList<>();
            TextView toggle = Ui.text(this, "Tick all or none", 13, Tokens.SECONDARY);
            toggle.setPadding(Tokens.dp(12), Tokens.dp(18), Tokens.dp(8), Tokens.dp(8));
            toggle.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    boolean any = false;
                    for (boolean b : selected) any |= b;
                    java.util.Arrays.fill(selected, !any);
                    for (CheckBox cb : boxes) cb.setChecked(!any);
                    describe.run();
                }
            });
            head.addView(toggle);
            s.add(head);
            int shown = 0;
            for (int i = 0; i < meta.files.size(); i++) {
                final Meta.FileEntry f = meta.files.get(i);
                if (f.pad) continue;
                if (++shown > 250) {
                    s.message("And " + (real - 250) + " more files, which follow the Tick all or none switch.");
                    break;
                }
                final int index = i;
                String shortPath = f.path.substring(meta.name.length() + 1);
                final CheckBox cb = new CheckBox(this);
                cb.setChecked(true);
                cb.setButtonTintList(new ColorStateList(new int[][] {{android.R.attr.state_checked}, {}}, new int[] {Tokens.CLAY, Tokens.MUTED}));
                cb.setText(shortPath + "\n" + Tokens.size(f.length));
                cb.setTextColor(Tokens.NAME);
                cb.setTextSize(14);
                cb.setTypeface(Tokens.sans(400));
                cb.setLineSpacing(0, 1.25f);
                cb.setPadding(Tokens.dp(8), Tokens.dp(9), Tokens.dp(8), Tokens.dp(9));
                cb.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
                    @Override public void onCheckedChanged(android.widget.CompoundButton b, boolean on) {
                        selected[index] = on;
                        describe.run();
                    }
                });
                boxes.add(cb);
                s.add(cb);
            }
        }
        download.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                final long need = (Long) download.getTag();
                if (need == 0 && download.getAlpha() < 1f) return;
                boolean all = true;
                for (boolean b : selected) all &= b;
                final boolean[] sel = all ? null : selected.clone();
                beginDownload(need, new FolderUse() {
                    @Override public void use(Uri tree) {
                        try {
                            engine.add(meta, sel, tree);
                            Ui.closeAll(sheets);
                            showTab(1);
                        } catch (Exception e) {
                            toast("The download could not be saved: " + e.getMessage());
                        }
                    }
                });
            }
        });
        s.add(download);
        s.show();
    }

    private void directSheet(final Search.Result r) {
        final Ui.Sheet s = sheet(r.title);
        final TextView facts = Ui.text(this, "", 14, Tokens.SECONDARY);
        facts.setLineSpacing(0, 1.45f);
        facts.setPadding(Tokens.dp(8), 0, Tokens.dp(8), Tokens.dp(4));
        s.add(facts);
        final TextView download = Ui.button(this, "Download", true, null);
        final Runnable describe = new Runnable() {
            @Override public void run() {
                StringBuilder sb = new StringBuilder();
                if (r.detail != null && !r.detail.isEmpty()) sb.append(r.detail).append('\n');
                sb.append("Pasted link".equals(r.source) ? "Direct download" : "Direct download from " + r.source);
                if (r.size > 0) sb.append(DOT).append(Tokens.size(r.size));
                sb.append('\n').append("Saved as ").append(r.fileName);
                if (r.directUrl == null) sb.append('\n').append(r.checked ? "The download address could not be found." : "Finding the download address.");
                facts.setText(sb);
                download.setAlpha(r.directUrl == null ? 0.45f : 1f);
                download.setText(r.size > 0 ? "Download" + DOT + Tokens.size(r.size) : "Download");
            }
        };
        describe.run();
        // Find the address if needed, then ask the site how large the file is.
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    if (r.directUrl == null && r.resolve != null) Search.FDroid.resolve(r);
                    if (r.directUrl != null && r.size <= 0) {
                        java.net.HttpURLConnection c = WebSeed.open(r.directUrl, 0, 0, 10000);
                        String cr = c.getHeaderField("Content-Range");
                        if (cr != null && cr.indexOf('/') > 0 && !cr.endsWith("*")) r.size = Long.parseLong(cr.substring(cr.lastIndexOf('/') + 1).trim());
                        c.disconnect();
                    }
                } catch (Exception ignored) { }
                r.checked = true;
                ui.post(describe);
            }
        }).start();
        download.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (r.directUrl == null) return;
                beginDownload(Math.max(0, r.size), new FolderUse() {
                    @Override public void use(Uri tree) {
                        engine.addDirect(r.directUrl, r.fileName, r.size, tree);
                        Ui.closeAll(sheets);
                        showTab(1);
                    }
                });
            }
        });
        s.add(download);
        s.show();
    }

    // ---------- choosing where to save ----------

    private void beginDownload(final long need, final FolderUse use) {
        boolean ask = android.os.Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                && !engine.prefs.getBoolean("askedNotify", false);
        if (!ask) {
            chooseFolder(need, use);
            return;
        }
        engine.prefs.edit().putBoolean("askedNotify", true).apply();
        final Ui.Sheet s = sheet("Allow notifications");
        s.message("Claude Torrent shows one notification while downloads run in the background, and one when a download finishes. Android asks for your permission first.");
        s.add(Ui.button(this, "Continue", true, new View.OnClickListener() {
            @Override public void onClick(View v) {
                s.close();
                afterNotifyAsk = new Runnable() {
                    @Override public void run() {
                        chooseFolder(need, use);
                    }
                };
                requestPermissions(new String[] {Manifest.permission.POST_NOTIFICATIONS}, ASK_NOTIFY);
            }
        }));
        s.add(Ui.button(this, "Not now", false, new View.OnClickListener() {
            @Override public void onClick(View v) {
                s.close();
                chooseFolder(need, use);
            }
        }));
        s.show();
    }

    @Override public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        if (code == ASK_NOTIFY && afterNotifyAsk != null) {
            Runnable r = afterNotifyAsk;
            afterNotifyAsk = null;
            r.run();
        }
    }

    private void chooseFolder(final long need, final FolderUse use) {
        String last = engine.prefs.getString("lastTree", null);
        final Uri lastTree = last == null ? null : Uri.parse(last);
        if (lastTree == null || !SafStorage.canWrite(this, lastTree)) {
            pickFolder(need, use);
            return;
        }
        final Ui.Sheet s = sheet("Where to save");
        s.add(Ui.row(this, "Use the same folder", SafStorage.folderName(lastTree), null, new View.OnClickListener() {
            @Override public void onClick(View v) {
                s.close();
                checkSpace(lastTree, need, use);
            }
        }));
        s.add(Ui.row(this, "Choose another folder", null, null, new View.OnClickListener() {
            @Override public void onClick(View v) {
                s.close();
                pickFolder(need, use);
            }
        }));
        s.show();
    }

    private void pickFolder(long need, FolderUse use) {
        pendingFolder = use;
        pendingNeed = need;
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try {
            startActivityForResult(i, PICK_FOLDER);
        } catch (Exception e) {
            toast("This phone has no folder picker");
        }
    }

    @Override protected void onActivityResult(int code, int result, Intent data) {
        if (code == VOICE) {
            ArrayList<String> said = result == RESULT_OK && data != null ? data.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS) : null;
            if (said != null && !said.isEmpty()) {
                box.setText(said.get(0));
                submit(said.get(0));
            }
            return;
        }
        if (code == BACKUP || code == RESTORE) {
            if (result != RESULT_OK || data == null || data.getData() == null) return;
            try {
                if (code == BACKUP) {
                    org.json.JSONObject o = new org.json.JSONObject();
                    for (java.util.Map.Entry<String, ?> e : engine.prefs.getAll().entrySet()) {
                        if (BACKUP_KEYS.contains(e.getKey())) o.put(e.getKey(), e.getValue());
                    }
                    o.put("app", "Claude Torrent backup");
                    try (java.io.OutputStream out = getContentResolver().openOutputStream(data.getData())) {
                        out.write(o.toString(2).getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    }
                    toast("Backup saved");
                } else {
                    byte[] bytes;
                    try (java.io.InputStream in = getContentResolver().openInputStream(data.getData())) {
                        bytes = Tracker.readAll(in, 4 << 20);
                    }
                    org.json.JSONObject o = new org.json.JSONObject(new String(bytes, java.nio.charset.StandardCharsets.UTF_8));
                    if (!"Claude Torrent backup".equals(o.optString("app"))) throw new java.io.IOException("not a backup");
                    android.content.SharedPreferences.Editor ed = engine.prefs.edit();
                    for (String k : BACKUP_KEYS) {
                        if (!o.has(k)) continue;
                        Object v = o.get(k);
                        if (v instanceof Boolean) ed.putBoolean(k, (Boolean) v);
                        else if (v instanceof Integer) ed.putInt(k, (Integer) v);
                        else if (v instanceof String) ed.putString(k, (String) v);
                    }
                    ed.apply();
                    engine.applySettings();
                    Ui.closeAll(sheets);
                    recreate();
                }
            } catch (Exception e) {
                toast(code == BACKUP ? "The backup could not be saved" : "That file is not a Claude Torrent backup");
            }
            return;
        }
        if (code != PICK_FOLDER) return;
        FolderUse use = pendingFolder;
        pendingFolder = null;
        if (result != RESULT_OK || data == null || data.getData() == null || use == null) return;
        Uri tree = data.getData();
        try {
            getContentResolver().takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        } catch (Exception e) {
            Ui.Sheet s = sheet("That folder cannot be used");
            s.message("Android did not give lasting access to it. Choose another folder.");
            s.show();
            return;
        }
        engine.prefs.edit().putString("lastTree", tree.toString()).apply();
        checkSpace(tree, pendingNeed, use);
    }

    private void checkSpace(final Uri tree, final long need, final FolderUse use) {
        long free = SafStorage.freeSpace(tree);
        if (free < 0 || need <= 0 || free >= need + (50L << 20)) {
            use.use(tree);
            return;
        }
        final Ui.Sheet s = sheet("Not enough free space");
        s.message("This download needs " + Tokens.size(need) + ". The storage holding " + SafStorage.folderName(tree) + " has " + Tokens.size(free) + " free.");
        s.add(Ui.button(this, "Choose another folder", true, new View.OnClickListener() {
            @Override public void onClick(View v) {
                s.close();
                pickFolder(need, use);
            }
        }));
        s.add(Ui.button(this, "Download anyway", false, new View.OnClickListener() {
            @Override public void onClick(View v) {
                s.close();
                use.use(tree);
            }
        }));
        s.show();
    }

    // ---------- downloads ----------

    private void refreshDownloads() {
        if (tabDownloads == null) return;
        int active = 0;
        for (Engine.Item it : engine.items) if (it.want) active++;
        tabDownloads.setText(active > 0 ? "Downloads" + DOT + active : "Downloads");
        if (tab != 1) return;
        downloadAdapter.notifyDataSetChanged();
        int running = engine.activeCount();
        totalLine.setText(engine.items.isEmpty() ? "" : running == 0 ? engine.items.size() + (engine.items.size() == 1 ? " item" : " items") + DOT + "nothing active"
                : running + " active" + DOT + Tokens.size(engine.totalSpeed()) + "/s");
        downloadsEmpty.setVisibility(engine.items.isEmpty() ? View.VISIBLE : View.GONE);
    }

    private static String progressLine(Download d) {
        StringBuilder sb = new StringBuilder();
        int s = d.state;
        if (s == Download.FINISHED) return Tokens.size(d.wantedBytes);
        sb.append(String.format(java.util.Locale.UK, "%.1f%%", d.progress() * 100));
        if (d.wantedBytes > 0 && s != Download.CHECKING) sb.append(" of ").append(Tokens.size(d.wantedBytes));
        if (s == Download.DOWNLOADING) {
            sb.append(DOT).append(Tokens.size(d.speedDown())).append("/s");
            long eta = d.eta();
            if (eta >= 0) sb.append(DOT).append(Tokens.duration(eta));
        }
        return sb.toString();
    }

    private static String stateLine(Download d) {
        StringBuilder sb = new StringBuilder(Download.label(d.state));
        if (d.reason != null) return sb.append(DOT).append(d.reason).toString();
        if (d.active() && !d.isDirect()) {
            int seeds = d.seeds();
            if (seeds >= 0) sb.append(DOT).append(seeds).append(seeds == 1 ? " seed" : " seeds");
            int n = d.connectedPeers();
            sb.append(DOT).append(n).append(n == 1 ? " peer connected" : " peers connected");
            if (d.webSeedWorking) sb.append(DOT).append("web seed");
        }
        return sb.toString();
    }

    private static int barColour(Download d) {
        if (d.state == Download.FINISHED) return Tokens.SAGE;
        if (d.state == Download.ERROR) return Tokens.RED;
        return d.active() ? Tokens.CLAY : Tokens.MUTED;
    }

    private final class DownloadAdapter extends BaseAdapter {
        @Override public int getCount() { return engine == null ? 0 : engine.items.size(); }
        @Override public Object getItem(int i) { return engine.items.get(i); }
        @Override public long getItemId(int i) { return i; }

        @Override public View getView(int i, View v, ViewGroup parent) {
            Context c = MainActivity.this;
            LinearLayout row = (LinearLayout) v;
            if (row == null) {
                row = new LinearLayout(c);
                row.setOrientation(LinearLayout.VERTICAL);
                row.setPadding(Tokens.dp(8), Tokens.dp(14), Tokens.dp(8), Tokens.dp(14));
                row.setBackground(Tokens.pressable(0, Tokens.CARD, 14, 0));
                LinearLayout head = new LinearLayout(c);
                head.setGravity(Gravity.BOTTOM);
                TextView name = Ui.serif(c, "", 17, Tokens.NAME);
                name.setMaxLines(2);
                name.setEllipsize(TextUtils.TruncateAt.END);
                head.addView(name, new LinearLayout.LayoutParams(0, Ui.WRAP, 1));
                TextView pct = Ui.serif(c, "", 20, Tokens.TEXT);
                pct.setFontFeatureSettings("tnum");
                pct.setPadding(Tokens.dp(14), 0, 0, 0);
                head.addView(pct);
                row.addView(head);
                LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(Ui.MATCH, Tokens.dp(4));
                bl.topMargin = Tokens.dp(10);
                row.addView(new Ui.Bar(c), bl);
                TextView a = Ui.text(c, "", 13, Tokens.SECONDARY);
                a.setFontFeatureSettings("tnum");
                a.setSingleLine(true);
                a.setPadding(0, Tokens.dp(9), 0, 0);
                row.addView(a);
                TextView b = Ui.text(c, "", 13, Tokens.MUTED);
                b.setMaxLines(2);
                b.setPadding(0, Tokens.dp(5), 0, 0);
                row.addView(b);
            }
            Download d = engine.items.get(i).d;
            LinearLayout head = (LinearLayout) row.getChildAt(0);
            ((TextView) head.getChildAt(0)).setText(d.name());
            TextView pct = (TextView) head.getChildAt(1);
            pct.setText(d.state == Download.METADATA ? "" : (int) Math.floor(d.progress() * 100) + "%");
            pct.setTextColor(d.state == Download.FINISHED ? Tokens.SAGE : d.active() ? Tokens.TEXT : Tokens.MUTED);
            ((Ui.Bar) row.getChildAt(1)).set(d.progress(), barColour(d));
            ((TextView) row.getChildAt(2)).setText(progressLine(d));
            TextView b = (TextView) row.getChildAt(3);
            b.setText(stateLine(d));
            b.setTextColor(d.state == Download.ERROR ? Tokens.RED : d.reason != null ? Tokens.KRAFT : Tokens.MUTED);
            return row;
        }
    }

    /** Details and actions for one download. A long press shows the actions alone. */
    private void downloadSheet(final Engine.Item it, boolean details) {
        final Download d = it.d;
        final Ui.Sheet s = sheet(d.name());
        if (details) {
            final Ui.Bar bar = new Ui.Bar(this);
            LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(Ui.MATCH, Tokens.dp(3));
            bl.setMargins(Tokens.dp(8), Tokens.dp(2), Tokens.dp(8), Tokens.dp(12));
            s.body.addView(bar, bl);
            final TextView info = s.message("");
            sheetTicker = new Runnable() {
                @Override public void run() {
                    if (!s.isOpen()) return;
                    bar.set(d.progress(), barColour(d));
                    StringBuilder sb = new StringBuilder();
                    sb.append(stateLine(d)).append('\n').append(progressLine(d));
                    if (d.active() && Config.share && !d.isDirect()) sb.append('\n').append("Sharing at ").append(Tokens.size(d.speedUp())).append("/s");
                    sb.append('\n').append("Saved in ").append(SafStorage.folderName(it.tree));
                    if (!d.isDirect() && d.meta != null) sb.append(DOT).append(d.meta.files.size()).append(d.meta.files.size() == 1 ? " file" : " files");
                    info.setText(sb);
                    ui.postDelayed(this, 1000);
                }
            };
            sheetTicker.run();
        }
        int st = d.state;
        if (d.needsFolder) {
            s.add(Ui.button(this, "Choose the folder again", true, new View.OnClickListener() {
                @Override public void onClick(View v) {
                    s.close();
                    pickFolder(0, new FolderUse() {
                        @Override public void use(Uri tree) {
                            engine.setFolder(it, tree);
                        }
                    });
                }
            }));
        }
        if (st != Download.FINISHED) {
            final boolean running = it.want;
            s.add(Ui.row(this, running ? "Pause" : "Resume", null, null, new View.OnClickListener() {
                @Override public void onClick(View v) {
                    s.close();
                    if (running) engine.pause(it); else engine.resume(it);
                }
            }));
        }
        s.add(Ui.row(this, "Open folder", SafStorage.folderName(it.tree), null, new View.OnClickListener() {
            @Override public void onClick(View v) {
                s.close();
                try {
                    Intent i = new Intent(Intent.ACTION_VIEW);
                    i.setDataAndType(SafStorage.folderViewUri(it.tree), "vnd.android.document/directory");
                    i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    startActivity(i);
                } catch (Exception e) {
                    toast("No app can show this folder");
                }
            }
        }));
        if (st != Download.FINISHED && !d.isDirect()) {
            final LinearLayout seq = Ui.row(this, "Download in order", "First piece to last, so a film or album can be opened before it is complete", d.sequential ? "On" : "Off", null);
            ((TextView) seq.findViewWithTag("value")).setTextColor(d.sequential ? Tokens.CLAY : Tokens.MUTED);
            seq.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    d.sequential = !d.sequential;
                    TextView val = (TextView) seq.findViewWithTag("value");
                    val.setText(d.sequential ? "On" : "Off");
                    val.setTextColor(d.sequential ? Tokens.CLAY : Tokens.MUTED);
                    engine.save();
                }
            });
            s.add(seq);
        }
        if ((st == Download.FINISHED || d.doneBytes > 0) && d.meta != null && d.meta.files.size() == 1) {
            s.add(Ui.row(this, st == Download.FINISHED ? "Open file" : "Open what has arrived so far", null, null, new View.OnClickListener() {
                @Override public void onClick(View v) {
                    s.close();
                    openFile(it);
                }
            }));
        }
        if (!d.isDirect()) {
            s.add(Ui.row(this, "Re-check", "Read the saved files again and fetch anything missing", null, new View.OnClickListener() {
                @Override public void onClick(View v) {
                    s.close();
                    engine.recheck(it);
                }
            }));
        }
        s.add(Ui.row(this, d.isDirect() ? "Copy link" : "Copy magnet link", null, null, new View.OnClickListener() {
            @Override public void onClick(View v) {
                s.close();
                String link = d.isDirect() ? d.directUrl : d.meta.magnet();
                ((ClipboardManager) getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("link", link));
                if (android.os.Build.VERSION.SDK_INT < 33) toast("Copied");
            }
        }));
        s.add(Ui.row(this, "Remove", null, null, new View.OnClickListener() {
            @Override public void onClick(View v) {
                s.close();
                removeSheet(it);
            }
        }));
        s.show();
    }

    private void manageSheet() {
        final Ui.Sheet s = sheet("Downloads");
        s.add(Ui.row(this, "Pause all", null, null, new View.OnClickListener() {
            @Override public void onClick(View v) {
                s.close();
                engine.pauseAll();
            }
        }));
        s.add(Ui.row(this, "Resume all", null, null, new View.OnClickListener() {
            @Override public void onClick(View v) {
                s.close();
                engine.resumeAll();
            }
        }));
        s.add(Ui.row(this, "Clear finished", "Takes them off this list. The files stay in their folders.", null, new View.OnClickListener() {
            @Override public void onClick(View v) {
                s.close();
                engine.clearFinished();
            }
        }));
        s.show();
    }

    private void removeSheet(final Engine.Item it) {
        final Ui.Sheet s = sheet("Remove this download?");
        s.message(it.d.name());
        s.add(Ui.button(this, "Remove and keep the files", true, new View.OnClickListener() {
            @Override public void onClick(View v) {
                s.close();
                engine.remove(it, false);
            }
        }));
        s.add(Ui.button(this, "Remove and delete the files", false, new View.OnClickListener() {
            @Override public void onClick(View v) {
                s.close();
                engine.remove(it, true);
            }
        }));
        s.add(Ui.button(this, "Cancel", false, new View.OnClickListener() {
            @Override public void onClick(View v) {
                s.close();
            }
        }));
        s.show();
    }

    private void openFile(final Engine.Item it) {
        new Thread(new Runnable() {
            @Override public void run() {
                final Uri u = SafStorage.fileUri(MainActivity.this, it.tree, it.d.meta, 0);
                ui.post(new Runnable() {
                    @Override public void run() {
                        if (u == null) {
                            toast("The file is no longer in the folder");
                            return;
                        }
                        String name = it.d.meta.files.get(0).path;
                        int dot = name.lastIndexOf('.');
                        String mime = dot < 0 ? null : MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substring(dot + 1).toLowerCase());
                        try {
                            Intent i = new Intent(Intent.ACTION_VIEW);
                            i.setDataAndType(u, mime == null ? "*/*" : mime);
                            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                            startActivity(i);
                        } catch (Exception e) {
                            toast("No app can open this file");
                        }
                    }
                });
            }
        }).start();
    }

    // ---------- settings ----------

    private void settingsSheet() {
        hideKeyboard();
        final Ui.Sheet s = sheet("Settings");
        s.add(toggle("Share while downloading", "Upload pieces to others while a download runs", "share", true));
        int limit = engine.uploadLimitKb();
        s.add(Ui.row(this, "Upload limit", null, limit == 0 ? "No limit" : limit + " KB/s", new View.OnClickListener() {
            @Override public void onClick(View v) {
                s.close();
                numberSheet("uploadLimit", "Upload limit");
            }
        }));
        int dl = engine.prefs.getInt("downloadLimit", 0);
        s.add(Ui.row(this, "Download limit", null, dl == 0 ? "No limit" : dl + " KB/s", new View.OnClickListener() {
            @Override public void onClick(View v) {
                s.close();
                numberSheet("downloadLimit", "Download limit");
            }
        }));
        s.add(toggle("Download over Wi-Fi only", "Wait when the phone is on mobile data", "wifiOnly", false));
        final LinearLayout max = Ui.row(this, "Maximum active downloads", "Tap to change, from 1 to 6", String.valueOf(engine.maxActive()), null);
        max.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                int n = engine.maxActive() % 6 + 1;
                engine.prefs.edit().putInt("maxActive", n).apply();
                ((TextView) max.findViewWithTag("value")).setText(String.valueOf(n));
                v.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK);
                engine.schedule();
            }
        });
        s.add(max);
        s.add(toggle("Find peers without trackers", "Uses the DHT network, so magnet links work when no tracker answers", "dht", true));
        s.add(toggle("Peer exchange", "Connected peers tell the app about other peers", "pex", true));
        s.add(toggle("Accept incoming connections", Config.listenPort > 0
                ? "Listening on port " + Config.listenPort + (engine.portMapped ? ". The router opened it." : ". The router did not open it, so only peers on this network can connect in.")
                : "Other peers can connect to this phone", "incoming", true));
        s.add(toggle("Continue after a restart", "Unfinished downloads start again when the phone starts", "bootResume", true));
        s.add(Ui.row(this, "Tracker list", "Used for magnet links that carry no trackers", Trackers.current.length + "", new View.OnClickListener() {
            @Override public void onClick(View v) {
                s.close();
                trackerSheet();
            }
        }));
        s.add(Ui.row(this, "Favourites", "Results you saved with a long press", null, new View.OnClickListener() {
            @Override public void onClick(View v) {
                favouritesSheet();
            }
        }));
        s.add(toggle("Keep search history", "Show recent searches on the first page", "keepHistory", true));
        s.add(Ui.row(this, "Sources", "Switch sources on or off, and see which are working", null, new View.OnClickListener() {
            @Override public void onClick(View v) {
                s.close();
                sourcesSheet();
            }
        }));
        final String[] themes = {"Dark", "Light", "Same as the phone"};
        s.add(Ui.row(this, "Theme", null, themes[engine.prefs.getInt("theme", 0) % 3], new View.OnClickListener() {
            @Override public void onClick(View v) {
                engine.prefs.edit().putInt("theme", (engine.prefs.getInt("theme", 0) + 1) % 3).apply();
                Ui.closeAll(sheets);
                recreate();
            }
        }));
        s.add(Ui.row(this, "Save a backup", "Favourites, your sources, trackers and settings in one file", null, new View.OnClickListener() {
            @Override public void onClick(View v) {
                Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/json")
                        .putExtra(Intent.EXTRA_TITLE, "claude-torrent-backup.json");
                try {
                    startActivityForResult(i, BACKUP);
                } catch (Exception e) {
                    toast("No app can save the file");
                }
            }
        }));
        s.add(Ui.row(this, "Restore a backup", "Replaces favourites, your sources, trackers and settings", null, new View.OnClickListener() {
            @Override public void onClick(View v) {
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
                try {
                    startActivityForResult(i, RESTORE);
                } catch (Exception e) {
                    toast("No app can open the file");
                }
            }
        }));
        s.add(Ui.divider(this));
        TextView about = s.message("Claude Torrent 1.2. The built-in sources carry free, legally shareable files. Nothing leaves the phone except the searches and downloads you start.");
        about.setTextSize(13);
        about.setTextColor(Tokens.MUTED);
        about.setPadding(Tokens.dp(8), Tokens.dp(8), Tokens.dp(8), 0);
        s.show();
    }

    private LinearLayout toggle(String label, String detail, final String key, final boolean def) {
        final boolean on = engine.prefs.getBoolean(key, def);
        final LinearLayout row = Ui.row(this, label, detail, on ? "On" : "Off", null);
        final TextView value = (TextView) row.findViewWithTag("value");
        value.setTextColor(on ? Tokens.CLAY : Tokens.MUTED);
        row.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                boolean now = !engine.prefs.getBoolean(key, def);
                engine.prefs.edit().putBoolean(key, now).apply();
                value.setText(now ? "On" : "Off");
                value.setTextColor(now ? Tokens.CLAY : Tokens.MUTED);
                v.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK);
                engine.applySettings();
                engine.schedule();
            }
        });
        return row;
    }

    private EditText field(String text, boolean number) {
        EditText e = new EditText(this);
        e.setText(text);
        e.setTextColor(Tokens.TEXT);
        e.setTextSize(number ? 16 : 13);
        e.setTypeface(number ? Tokens.sans(400) : android.graphics.Typeface.MONOSPACE);
        e.setBackground(Tokens.round(Tokens.BOX, 12, Tokens.BORDER));
        e.setPadding(Tokens.dp(14), Tokens.dp(12), Tokens.dp(14), Tokens.dp(12));
        e.setInputType(number ? InputType.TYPE_CLASS_NUMBER
                : InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS | InputType.TYPE_TEXT_VARIATION_URI);
        if (!number) {
            e.setHorizontallyScrolling(true);
            e.setGravity(Gravity.TOP);
        }
        return e;
    }

    private void numberSheet(final String key, String title) {
        final Ui.Sheet s = sheet(title);
        s.message("In KB per second. 0 means no limit.");
        final EditText e = field(String.valueOf(engine.prefs.getInt(key, 0)), true);
        s.add(e);
        s.add(Ui.button(this, "Save", true, new View.OnClickListener() {
            @Override public void onClick(View v) {
                int n = 0;
                try {
                    n = Math.max(0, Math.min(100000, Integer.parseInt(e.getText().toString().trim())));
                } catch (NumberFormatException ignored) { }
                engine.prefs.edit().putInt(key, n).apply();
                engine.applySettings();
                hideSheetKeyboard(e);
                s.close();
                settingsSheet();
            }
        }));
        s.show();
    }

    private void hideSheetKeyboard(View v) {
        ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(v.getWindowToken(), 0);
    }

    private void trackerSheet() {
        final Ui.Sheet s = sheet("Tracker list");
        s.message("One address on each line, starting with udp://, http:// or https://.");
        final EditText e = field(engine.trackerText().trim(), false);
        e.setMinLines(6);
        e.setMaxLines(12);
        s.add(e);
        s.add(Ui.button(this, "Save", true, new View.OnClickListener() {
            @Override public void onClick(View v) {
                engine.prefs.edit().putString("trackers", e.getText().toString()).apply();
                engine.applySettings();
                hideSheetKeyboard(e);
                s.close();
                toast(Trackers.current.length + " trackers saved");
            }
        }));
        s.add(Ui.button(this, "Put back the built-in list", false, new View.OnClickListener() {
            @Override public void onClick(View v) {
                engine.prefs.edit().remove("trackers").apply();
                engine.applySettings();
                e.setText(engine.trackerText().trim());
            }
        }));
        s.show();
    }

    private void sourcesSheet() {
        final Ui.Sheet s = sheet("Sources");
        s.message("The app tests each source once a day and after every search. A source that stops answering is rested, then tried again, so searches only wait for the ones that work. Tap a source to switch it off or on. Long-press any source to remove it, including the built-in ones.");
        final LinearLayout listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        s.add(listBox);
        final Runnable[] self0 = new Runnable[1];
        final Runnable fill = new Runnable() {
            @Override public void run() {
                listBox.removeAllViews();
                List<String> names = new ArrayList<>();
                for (Search.Provider p : Search.PROVIDERS) names.add(p.name());
                for (String[] page : Sources.RELEASE_PAGES) names.add(page[0]);
                boolean pagesGone = Search.REMOVED.contains("Open-source releases");
                for (String n : names) {
                    if (Search.REMOVED.contains(n) || (pagesGone && names.indexOf(n) >= Search.PROVIDERS.size())) continue;
                    Search.Status st = Search.status(n);
                    boolean page = names.indexOf(n) >= Search.PROVIDERS.size();
                    final String name = n;
                    final boolean off = Search.OFF.contains(n);
                    String value = off ? "Off" : st.error == null ? (st.checkedAt == 0 ? "Not tested yet" : "Working") : st.active ? "Slow" : "Resting";
                    String detail = st.error != null ? st.error : page ? "Official release page" : null;
                    final Runnable self = this;
                    final boolean own = isCustom(n);
                    if (own && detail == null) detail = "Added by you";
                    LinearLayout row = Ui.row(MainActivity.this, n, detail, value, page ? null : new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            if (off) Search.OFF.remove(name); else Search.OFF.add(name);
                            engine.prefs.edit().putString("sourcesOff", TextUtils.join("\n", Search.OFF)).apply();
                            self.run();
                        }
                    });
                    ((TextView) row.findViewWithTag("value")).setTextColor(off ? Tokens.MUTED : st.error == null && st.checkedAt != 0 ? Tokens.SAGE : st.error == null ? Tokens.MUTED : Tokens.KRAFT);
                    if (page) row.setBackground(null);
                    row.setOnLongClickListener(new View.OnLongClickListener() {
                        @Override public boolean onLongClick(View v) {
                            if (own) {
                                List<String[]> list = customSources();
                                for (int i = list.size() - 1; i >= 0; i--) if (list.get(i)[0].equals(name)) list.remove(i);
                                saveCustom(list);
                            } else {
                                Search.REMOVED.add(name);
                                engine.prefs.edit().putString("sourcesRemoved", TextUtils.join("\n", Search.REMOVED)).apply();
                            }
                            Search.OFF.remove(name);
                            engine.prefs.edit().putString("sourcesOff", TextUtils.join("\n", Search.OFF)).apply();
                            v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                            toast("Removed " + name);
                            self.run();
                            return true;
                        }
                    });
                    listBox.addView(row);
                }
                if (!Search.REMOVED.isEmpty()) {
                    listBox.addView(Ui.row(MainActivity.this, "Bring back the built-in sources", Search.REMOVED.size() + " removed", null, new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            Search.REMOVED.clear();
                            engine.prefs.edit().remove("sourcesRemoved").apply();
                            self0[0].run();
                        }
                    }));
                }
            }
        };
        self0[0] = fill;
        fill.run();
        final TextView check = Ui.button(this, "Test all sources now", true, null);
        check.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                check.setText("Testing");
                check.setEnabled(false);
                new Thread(new Runnable() {
                    @Override public void run() {
                        engine.refreshSources();
                        ui.post(new Runnable() {
                            @Override public void run() {
                                check.setText("Test all sources now");
                                check.setEnabled(true);
                                if (s.isOpen()) fill.run();
                            }
                        });
                    }
                }).start();
            }
        });
        s.add(check);
        s.add(Ui.button(this, "Add a source", false, new View.OnClickListener() {
            @Override public void onClick(View v) {
                s.close();
                addSourceSheet();
            }
        }));
        s.show();
    }

    private boolean isCustom(String name) {
        for (String[] e : customSources()) if (e[0].equals(name)) return true;
        return false;
    }

    private List<String[]> customSources() {
        List<String[]> out = new ArrayList<>();
        for (String line : engine.prefs.getString("customSources", "").split("\n")) {
            String[] e = line.split("\t");
            if (e.length == 2 && !e[0].isEmpty()) out.add(e);
        }
        return out;
    }

    private void saveCustom(List<String[]> list) {
        StringBuilder sb = new StringBuilder();
        for (String[] e : list) sb.append(e[0]).append('\t').append(e[1]).append('\n');
        engine.prefs.edit().putString("customSources", sb.toString()).apply();
        Search.setCustom(list);
    }

    private void addSourceSheet() {
        final Ui.Sheet s = sheet("Add a source");
        s.message("Give the source a name and its search address. Put %s where the search words go, for example https://example.org/search?q=%s. A feed address works too.");
        s.message("The app reads that page and lists every magnet link and .torrent link on it. If the links are one page further in, it opens up to ten matching results to find them. It cannot pass sign-in pages or verification checks. Any address is accepted, and what you add is your responsibility.");
        final EditText name = field("", false);
        name.setHint("Name");
        name.setHintTextColor(Tokens.HINT);
        name.setSingleLine(true);
        s.add(name);
        final EditText url = field("", false);
        url.setHint("https://example.org/search?q=%s");
        url.setHintTextColor(Tokens.HINT);
        url.setSingleLine(true);
        LinearLayout.LayoutParams ul = new LinearLayout.LayoutParams(Ui.MATCH, Ui.WRAP);
        ul.topMargin = Tokens.dp(10);
        s.add(url);
        url.setLayoutParams(ul);
        s.add(Ui.button(this, "Save", true, new View.OnClickListener() {
            @Override public void onClick(View v) {
                String n = name.getText().toString().replace('\t', ' ').replace('\n', ' ').trim();
                String u = url.getText().toString().trim().replace(" ", "%20");
                if (n.isEmpty()) {
                    toast("Give the source a name");
                    return;
                }
                if (!(u.startsWith("http://") || u.startsWith("https://")) || !u.contains("%s")) {
                    toast("The address must start with http and contain %s");
                    return;
                }
                for (Search.Provider p : Search.PROVIDERS) if (p.name().equalsIgnoreCase(n)) {
                    toast("That name is already used");
                    return;
                }
                List<String[]> list = customSources();
                list.add(new String[] {n, u});
                saveCustom(list);
                hideSheetKeyboard(url);
                s.close();
                sourcesSheet();
            }
        }));
        final TextView test = Ui.button(this, "Test this address", false, null);
        test.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                final String u = url.getText().toString().trim().replace(" ", "%20");
                if (!(u.startsWith("http://") || u.startsWith("https://")) || !u.contains("%s")) {
                    toast("The address must start with http and contain %s");
                    return;
                }
                test.setText("Testing");
                test.setEnabled(false);
                new Thread(new Runnable() {
                    @Override public void run() {
                        String msg;
                        try {
                            int n = Search.testCustom(u, "linux");
                            msg = n == 0 ? "The page answered, but no magnet or .torrent links were found for the word linux" : n + " links found for the word linux";
                        } catch (Exception e) {
                            msg = "The address could not be read. " + Search.plain(e);
                        }
                        final String say = msg;
                        ui.post(new Runnable() {
                            @Override public void run() {
                                test.setText("Test this address");
                                test.setEnabled(true);
                                toast(say);
                            }
                        });
                    }
                }).start();
            }
        });
        s.add(test);
        s.add(Ui.button(this, "Add several at once", false, new View.OnClickListener() {
            @Override public void onClick(View v) {
                hideSheetKeyboard(url);
                s.close();
                bulkSourceSheet();
            }
        }));
        s.show();
    }

    private void bulkSourceSheet() {
        final Ui.Sheet s = sheet("Add several sources");
        s.message("One source per line: the name, then |, then the search address with %s where the search words go.");
        final EditText lines = field("", false);
        lines.setHint("First source | https://example.org/search?q=%s\nSecond source | https://example.net/feed?search=%s");
        lines.setHintTextColor(Tokens.HINT);
        lines.setMinLines(5);
        lines.setMaxLines(10);
        s.add(lines);
        s.add(Ui.button(this, "Save", true, new View.OnClickListener() {
            @Override public void onClick(View v) {
                List<String[]> list = customSources();
                int added = 0, skipped = 0;
                for (String line : lines.getText().toString().split("\n")) {
                    line = line.trim();
                    if (line.isEmpty()) continue;
                    int bar = line.indexOf('|');
                    String n = bar < 0 ? "" : line.substring(0, bar).replace('\t', ' ').trim();
                    String u = bar < 0 ? "" : line.substring(bar + 1).trim().replace(" ", "%20");
                    boolean ok = !n.isEmpty() && (u.startsWith("http://") || u.startsWith("https://")) && u.contains("%s");
                    for (Search.Provider p : Search.PROVIDERS) if (p.name().equalsIgnoreCase(n)) ok = false;
                    for (String[] e : list) if (e[0].equalsIgnoreCase(n)) ok = false;
                    if (ok) {
                        list.add(new String[] {n, u});
                        added++;
                    } else {
                        skipped++;
                    }
                }
                if (added == 0) {
                    toast(skipped == 0 ? "Nothing to add" : "No line could be used. Check the format");
                    return;
                }
                saveCustom(list);
                toast(added + (added == 1 ? " source added" : " sources added") + (skipped > 0 ? ", " + skipped + " skipped" : ""));
                hideSheetKeyboard(lines);
                s.close();
                sourcesSheet();
            }
        }));
        s.show();
    }
}
