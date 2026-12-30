package com.wasil.contacts;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ContentProviderOperation;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.ContactsContract;
import android.provider.OpenableColumns;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.AbsListView;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * «جهاتي» — a local contacts book with recovery import: manual add, CSV /
 * VCF / WhatsApp exported-chat import with preview, paste-text extraction,
 * CSV/VCF export, and optional batch save to the phone address book.
 * No internet and no reading other apps: recovery works only on files/text
 * the user exports, shares, or pastes himself. READ/WRITE_CONTACTS are
 * requested only when the user taps batch-save. All database and file work
 * runs on a background executor; the list recycles rows and pages results.
 */
public final class MainActivity extends Activity {
    private static final int REQUEST_IMPORT = 41;
    private static final int REQUEST_EXPORT_CSV = 42;
    private static final int REQUEST_EXPORT_VCF = 43;
    private static final int REQUEST_IMPORT_CHAT = 44;
    private static final int REQUEST_IMPORT_VCF = 45;
    private static final int REQUEST_BATCH_PERMISSION = 46;
    private static final int PAGE_SIZE = 200;
    private static final long MAX_IMPORT_BYTES = 32L * 1024 * 1024;
    private static final String PREFS = "jahati";
    private static final String PREF_CODE = "default_country_code";

    // Palette, filled in onCreate for light/dark mode.
    private int ink, muted, green, accentText, bg, card, border, chipBg, danger;

    private ContactStore store;
    private SharedPreferences prefs;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final AtomicInteger loadGeneration = new AtomicInteger();

    private TextView countText;
    private TextView statusText;
    private EditText searchInput;
    private LinearLayout chipsRow;
    private LinearLayout selectionBar;
    private TextView selectionLabel;
    private ProgressBar progress;
    private ListView listView;
    private TextView emptyText;
    private ContactAdapter adapter;

    private String selectedGroup; // null = الكل
    private List<String> knownGroups = new ArrayList<>();
    private int totalCount;
    private int filteredCount;
    private boolean loading;
    private boolean hasMore;
    private boolean selectionMode;
    private final Set<Long> selectedIds = new HashSet<>();
    private List<ContactRecord> pendingBatchRecords;
    private String pendingBatchPrefix = "";
    private final Runnable debouncedLoad = () -> loadReset(false);

    // -------------------------------------------------------------- lifecycle

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setupPalette();
        store = new ContactStore(this);
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        String restoredSearch = "";
        if (savedInstanceState != null) {
            restoredSearch = savedInstanceState.getString("search", "");
            selectedGroup = savedInstanceState.getString("group", null);
        }
        buildScreen(restoredSearch);
        loadReset(true);
        if (savedInstanceState == null) handleIncomingIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIncomingIntent(intent);
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putString("search", searchInput.getText().toString());
        outState.putString("group", selectedGroup);
    }

    @Override
    protected void onDestroy() {
        mainHandler.removeCallbacks(debouncedLoad);
        executor.shutdownNow();
        if (store != null) store.close();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (selectionMode) {
            exitSelectionMode();
        } else {
            super.onBackPressed();
        }
    }

    private void setupPalette() {
        boolean dark = (getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        if (dark) {
            ink = Color.rgb(232, 240, 236);
            muted = Color.rgb(157, 179, 170);
            green = Color.rgb(35, 133, 110);
            accentText = Color.rgb(95, 199, 172);
            bg = Color.rgb(16, 22, 19);
            card = Color.rgb(27, 36, 32);
            border = Color.rgb(44, 58, 52);
            chipBg = Color.rgb(34, 48, 42);
            danger = Color.rgb(240, 130, 120);
        } else {
            ink = Color.rgb(25, 42, 39);
            muted = Color.rgb(94, 112, 107);
            green = Color.rgb(23, 107, 91);
            accentText = green;
            bg = Color.rgb(243, 247, 245);
            card = Color.WHITE;
            border = Color.rgb(222, 231, 227);
            chipBg = Color.rgb(231, 242, 238);
            danger = Color.rgb(166, 55, 52);
        }
    }

    private String defaultCode() {
        return PhoneNumbers.normalizeCode(prefs.getString(PREF_CODE, ""));
    }

    // ---------------------------------------------------------------- screen

    private void buildScreen(String restoredSearch) {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        page.setBackgroundColor(bg);
        page.setPadding(dp(16), dp(18), dp(16), dp(10));

        // Header: title + count, add button.
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.addView(text("جهاتي", 27, ink, true));
        countText = text("", 13, muted, false);
        titles.addView(countText);
        header.addView(titles, new LinearLayout.LayoutParams(0, -2, 1));
        Button addButton = button("+ إضافة", true);
        addButton.setOnClickListener(v -> showContactForm(null));
        header.addView(addButton, wrap());
        page.addView(header, margin(0, 0, 0, 12));

        // Compact actions row.
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        Button importButton = button("استيراد", false);
        Button exportButton = button("تصدير", false);
        Button settingsButton = button("الإعدادات", false);
        importButton.setOnClickListener(v -> showImportChoice());
        exportButton.setOnClickListener(v -> showExportChoice());
        settingsButton.setOnClickListener(v -> showSettings());
        actions.addView(importButton, weighted(1, 0, 8));
        actions.addView(exportButton, weighted(1, 0, 8));
        actions.addView(settingsButton, weighted(1, 0, 0));
        page.addView(actions, margin(0, 0, 0, 10));
        page.addView(buildGuideCard(), margin(0, 0, 0, 10));

        // Search.
        searchInput = input("بحث بالاسم أو الرقم أو المجموعة", false);
        searchInput.setSingleLine(true);
        searchInput.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        if (!restoredSearch.isEmpty()) searchInput.setText(restoredSearch);
        searchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {
                mainHandler.removeCallbacks(debouncedLoad);
                mainHandler.postDelayed(debouncedLoad, 250);
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        page.addView(searchInput, margin(0, 0, 0, 8));

        // Group filter chips.
        HorizontalScrollView chipsScroll = new HorizontalScrollView(this);
        chipsScroll.setHorizontalScrollBarEnabled(false);
        chipsScroll.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        chipsRow = new LinearLayout(this);
        chipsRow.setOrientation(LinearLayout.HORIZONTAL);
        chipsRow.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        chipsScroll.addView(chipsRow);
        page.addView(chipsScroll, margin(0, 0, 0, 8));

        // Selection bar (hidden until long-press).
        selectionBar = new LinearLayout(this);
        selectionBar.setOrientation(LinearLayout.HORIZONTAL);
        selectionBar.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        selectionBar.setGravity(Gravity.CENTER_VERTICAL);
        selectionBar.setPadding(dp(12), dp(6), dp(12), dp(6));
        selectionBar.setBackground(shape(chipBg, border, 13));
        selectionLabel = text("", 14, ink, true);
        selectionBar.addView(selectionLabel, new LinearLayout.LayoutParams(0, -2, 1));
        Button selectAll = smallButton("تحديد الكل");
        Button saveSelected = smallButton("حفظ بالدفتر");
        Button deleteSelected = smallButton("حذف");
        deleteSelected.setTextColor(danger);
        Button cancelSelection = smallButton("إلغاء");
        selectAll.setOnClickListener(v -> {
            for (ContactRecord r : adapter.items) selectedIds.add(r.id);
            updateSelectionUi();
            adapter.notifyDataSetChanged();
        });
        saveSelected.setOnClickListener(v -> startBatchSave());
        deleteSelected.setOnClickListener(v -> confirmBulkDelete());
        cancelSelection.setOnClickListener(v -> exitSelectionMode());
        selectionBar.addView(selectAll, wrap());
        selectionBar.addView(saveSelected, wrap());
        selectionBar.addView(deleteSelected, wrap());
        selectionBar.addView(cancelSelection, wrap());
        selectionBar.setVisibility(View.GONE);
        page.addView(selectionBar, margin(0, 0, 0, 8));

        // Progress + status.
        progress = new ProgressBar(this);
        progress.setIndeterminate(true);
        progress.setVisibility(View.GONE);
        page.addView(progress, margin(0, 0, 0, 4));
        statusText = text("", 13, muted, false);
        statusText.setVisibility(View.GONE);
        page.addView(statusText, margin(2, 0, 2, 6));

        // Recycling list + empty state.
        FrameLayout listArea = new FrameLayout(this);
        listView = new ListView(this);
        listView.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        listView.setDivider(new ColorDrawable(Color.TRANSPARENT));
        listView.setDividerHeight(dp(8));
        listView.setClipToPadding(false);
        listView.setPadding(0, 0, 0, dp(16));
        adapter = new ContactAdapter();
        listView.setAdapter(adapter);
        listView.setOnItemClickListener((parent, view, position, id) -> {
            ContactRecord record = adapter.items.get(position);
            if (selectionMode) {
                toggleSelected(record.id);
            } else {
                showContactActions(record);
            }
        });
        listView.setOnItemLongClickListener((parent, view, position, id) -> {
            if (!selectionMode) {
                selectionMode = true;
                toggleSelected(adapter.items.get(position).id);
            }
            return true;
        });
        listView.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override public void onScrollStateChanged(AbsListView view, int state) {}
            @Override public void onScroll(AbsListView view, int first, int visible, int total) {
                if (hasMore && !loading && total > 0 && first + visible >= total - 20) {
                    loadMore();
                }
            }
        });
        listArea.addView(listView, new FrameLayout.LayoutParams(-1, -1));
        emptyText = text("", 15, muted, false);
        emptyText.setGravity(Gravity.CENTER);
        emptyText.setPadding(dp(24), dp(24), dp(24), dp(24));
        emptyText.setVisibility(View.GONE);
        listArea.addView(emptyText, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));
        page.addView(listArea, new LinearLayout.LayoutParams(-1, 0, 1));

        setContentView(page);
        rebuildChips();
    }

    private void rebuildChips() {
        chipsRow.removeAllViews();
        chipsRow.addView(chip("الكل", selectedGroup == null, () -> {
            selectedGroup = null;
            rebuildChips();
            loadReset(false);
        }));
        for (String group : knownGroups) {
            chipsRow.addView(chip(group, group.equals(selectedGroup), () -> {
                selectedGroup = group;
                rebuildChips();
                loadReset(false);
            }));
        }
    }

    private TextView chip(String label, boolean selected, Runnable onClick) {
        TextView chip = text(label, 14, selected ? Color.WHITE : ink, selected);
        chip.setPadding(dp(16), dp(8), dp(16), dp(8));
        chip.setBackground(shape(selected ? green : chipBg, selected ? green : border, 20));
        chip.setOnClickListener(v -> onClick.run());
        LinearLayout.LayoutParams params = wrap();
        params.setMargins(0, 0, dp(8), 0);
        chip.setLayoutParams(params);
        return chip;
    }

    // ---------------------------------------------------------------- loading

    private void loadReset(boolean refreshGroups) {
        final int generation = loadGeneration.incrementAndGet();
        final String query = searchInput.getText().toString();
        final String group = selectedGroup;
        loading = true;
        executor.execute(() -> {
            int total = store.count();
            int filtered = store.countFiltered(query, group);
            List<ContactRecord> pageItems = store.find(query, group, PAGE_SIZE, 0);
            List<String> groups = refreshGroups ? store.groups() : null;
            mainHandler.post(() -> {
                if (generation != loadGeneration.get() || isFinishing()) return;
                loading = false;
                totalCount = total;
                filteredCount = filtered;
                hasMore = pageItems.size() < filtered;
                adapter.setItems(pageItems);
                if (groups != null) {
                    knownGroups = groups;
                    if (selectedGroup != null && !knownGroups.contains(selectedGroup)) {
                        selectedGroup = null;
                    }
                    rebuildChips();
                }
                updateCountAndEmpty(query);
            });
        });
    }

    private void loadMore() {
        final int generation = loadGeneration.get();
        final String query = searchInput.getText().toString();
        final String group = selectedGroup;
        final int offset = adapter.items.size();
        loading = true;
        executor.execute(() -> {
            List<ContactRecord> pageItems = store.find(query, group, PAGE_SIZE, offset);
            mainHandler.post(() -> {
                if (generation != loadGeneration.get() || isFinishing()) return;
                loading = false;
                adapter.appendItems(pageItems);
                hasMore = adapter.items.size() < filteredCount;
                updateCountAndEmpty(query);
            });
        });
    }

    private void updateCountAndEmpty(String query) {
        boolean filtering = !query.trim().isEmpty() || selectedGroup != null;
        countText.setText(filtering
                ? "النتائج: " + filteredCount + " من " + countLabel(totalCount)
                : countLabel(totalCount) + " • محفوظة على هذا الجهاز فقط");
        if (adapter.items.isEmpty()) {
            emptyText.setText(totalCount == 0
                    ? "لا توجد جهات بعد.\nاضغط «+ إضافة»، أو استورد محادثة جروب مصدّرة لاسترجاع أرقامه."
                    : "لا توجد نتائج مطابقة.");
            emptyText.setVisibility(View.VISIBLE);
        } else {
            emptyText.setVisibility(View.GONE);
        }
    }

    private String countLabel(int count) {
        if (count == 0) return "لا توجد جهات اتصال";
        if (count == 1) return "جهة اتصال واحدة";
        if (count == 2) return "جهتا اتصال";
        if (count <= 10) return count + " جهات اتصال";
        return count + " جهة اتصال";
    }

    // -------------------------------------------------------------- selection

    private void toggleSelected(long id) {
        if (!selectedIds.remove(id)) selectedIds.add(id);
        if (selectedIds.isEmpty()) {
            exitSelectionMode();
        } else {
            updateSelectionUi();
            adapter.notifyDataSetChanged();
        }
    }

    private void updateSelectionUi() {
        selectionBar.setVisibility(selectionMode ? View.VISIBLE : View.GONE);
        selectionLabel.setText("تم تحديد " + selectedIds.size());
    }

    private void exitSelectionMode() {
        selectionMode = false;
        selectedIds.clear();
        updateSelectionUi();
        adapter.notifyDataSetChanged();
    }

    private void confirmBulkDelete() {
        if (selectedIds.isEmpty()) return;
        final List<Long> ids = new ArrayList<>(selectedIds);
        new AlertDialog.Builder(this)
                .setTitle("حذف الجهات المحددة؟")
                .setMessage("سيُحذف " + ids.size() + " سجل من هذا الجهاز، ولا يمكن التراجع.")
                .setNegativeButton("إلغاء", null)
                .setPositiveButton("حذف", (dialog, which) -> {
                    setBusy(true, "جارٍ الحذف…");
                    executor.execute(() -> {
                        int deleted = store.deleteMany(ids);
                        mainHandler.post(() -> {
                            setBusy(false, "حُذف " + deleted + " سجل.");
                            exitSelectionMode();
                            loadReset(true);
                        });
                    });
                }).show();
    }

    // ------------------------------------------------------------ add / edit

    private void showContactForm(ContactRecord existing) {
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        form.setPadding(dp(20), dp(14), dp(20), dp(4));
        EditText nameInput = input("الاسم (اختياري)", false);
        EditText phoneInput = input("رقم الهاتف", true);
        EditText groupInput = input("المجموعة أو المصدر (اختياري)", false);
        if (existing != null) {
            nameInput.setText(existing.name);
            phoneInput.setText(existing.phone);
            groupInput.setText(existing.groupName);
        } else if (selectedGroup != null) {
            groupInput.setText(selectedGroup);
        }
        form.addView(nameInput, margin(0, 0, 0, 8));
        form.addView(phoneInput, margin(0, 0, 0, 8));
        form.addView(groupInput, margin(0, 0, 0, 4));

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(existing == null ? "إضافة جهة اتصال" : "تعديل جهة الاتصال")
                .setView(form)
                .setNegativeButton("إلغاء", null)
                .setPositiveButton(existing == null ? "إضافة" : "حفظ", null)
                .create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    String name = nameInput.getText().toString();
                    String phone = phoneInput.getText().toString().trim();
                    String group = groupInput.getText().toString();
                    if (!PhoneNumbers.isValid(phone, defaultCode())) {
                        toast("أدخل رقماً صالحاً من 7 إلى 15 خانة.");
                        return;
                    }
                    String code = defaultCode();
                    executor.execute(() -> {
                        int result;
                        if (existing == null) {
                            result = store.add(name, phone, group, code) >= 0 ? 1 : -1;
                        } else {
                            result = store.update(existing.id, name, phone, group, code);
                        }
                        mainHandler.post(() -> {
                            if (result == 1) {
                                dialog.dismiss();
                                toast(existing == null ? "تمت الإضافة." : "تم الحفظ.");
                                loadReset(true);
                            } else if (result == -1) {
                                toast("هذا الرقم موجود مسبقاً في الدفتر.");
                            } else {
                                toast("تعذر الحفظ، تحقق من الرقم.");
                            }
                        });
                    });
                }));
        dialog.show();
    }

    // --------------------------------------------------------- contact actions

    private void showContactActions(ContactRecord record) {
        String title = record.name.isEmpty() ? record.phone : record.name;
        String[] items = {"اتصال", "واتساب", "نسخ الرقم", "حفظ في دفتر الهاتف", "تعديل", "حذف"};
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setItems(items, (dialog, which) -> {
                    switch (which) {
                        case 0: dial(record); break;
                        case 1: openWhatsApp(record); break;
                        case 2: copyNumber(record); break;
                        case 3: saveToPhoneBook(record); break;
                        case 4: showContactForm(record); break;
                        case 5: confirmDeleteOne(record); break;
                        default: break;
                    }
                }).show();
    }

    private void dial(ContactRecord record) {
        try {
            startActivity(new Intent(Intent.ACTION_DIAL,
                    Uri.parse("tel:" + Uri.encode(record.phone))));
        } catch (ActivityNotFoundException e) {
            toast("لا يوجد تطبيق اتصال متاح.");
        }
    }

    private void openWhatsApp(ContactRecord record) {
        String international = PhoneNumbers.internationalDigits(record.phone, defaultCode());
        if (international.isEmpty()) {
            new AlertDialog.Builder(this)
                    .setTitle("واتساب")
                    .setMessage("هذا الرقم بصيغة محلية، وواتساب يحتاج الصيغة الدولية. "
                            + "عيّن «مفتاح الدولة الافتراضي» من الإعدادات، "
                            + "أو عدّل الرقم ليبدأ بمفتاح الدولة مثل ‎+967‎.")
                    .setNegativeButton("إلغاء", null)
                    .setPositiveButton("الإعدادات", (d, w) -> showSettings())
                    .show();
            return;
        }
        try {
            startActivity(new Intent(Intent.ACTION_VIEW,
                    Uri.parse("https://wa.me/" + international)));
        } catch (ActivityNotFoundException e) {
            toast("تعذر فتح واتساب على هذا الجهاز.");
        }
    }

    private void copyNumber(ContactRecord record) {
        ClipboardManager clipboard =
                (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboard != null) {
            clipboard.setPrimaryClip(ClipData.newPlainText("phone", record.phone));
            toast("نُسخ الرقم.");
        }
    }

    private void saveToPhoneBook(ContactRecord record) {
        Intent intent = new Intent(Intent.ACTION_INSERT);
        intent.setType(ContactsContract.Contacts.CONTENT_TYPE);
        if (!record.name.isEmpty()) {
            intent.putExtra(ContactsContract.Intents.Insert.NAME, record.name);
        }
        intent.putExtra(ContactsContract.Intents.Insert.PHONE, record.phone);
        try {
            startActivity(intent);
        } catch (ActivityNotFoundException e) {
            toast("تعذر فتح دفتر الهاتف.");
        }
    }

    private void confirmDeleteOne(ContactRecord record) {
        new AlertDialog.Builder(this)
                .setTitle("حذف جهة الاتصال؟")
                .setMessage("سيُحذف «" + (record.name.isEmpty() ? record.phone : record.name)
                        + "» من هذا الجهاز.")
                .setNegativeButton("إلغاء", null)
                .setPositiveButton("حذف", (dialog, which) -> executor.execute(() -> {
                    store.delete(record.id);
                    mainHandler.post(() -> {
                        toast("حُذفت جهة الاتصال.");
                        loadReset(true);
                    });
                })).show();
    }

    // ----------------------------------------------------------- import/export

    private void launchImport() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                "text/csv", "text/comma-separated-values",
                "application/vnd.ms-excel", "text/plain"});
        startActivityForResult(intent, REQUEST_IMPORT);
    }

    private void showExportChoice() {
        if (totalCount == 0) {
            toast("لا توجد جهات اتصال للتصدير بعد.");
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("تصدير الجهات")
                .setItems(new String[]{"ملف CSV (لـ Excel وغيره)", "ملف VCF (لدفتر الهاتف)",
                                "حفظ دفعة في دفتر الهاتف"},
                        (dialog, which) -> {
                            if (which == 2) startBatchSave();
                            else launchExport(
                                    which == 0 ? REQUEST_EXPORT_CSV : REQUEST_EXPORT_VCF);
                        })
                .show();
    }

    private void launchExport(int requestCode) {
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.putExtra(Intent.EXTRA_TITLE,
                requestCode == REQUEST_EXPORT_CSV ? "جهاتي.csv" : "جهاتي.vcf");
        intent.setType(requestCode == REQUEST_EXPORT_CSV ? "text/csv" : "text/vcard");
        startActivityForResult(intent, requestCode);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        if (requestCode == REQUEST_IMPORT) importCsv(uri);
        else if (requestCode == REQUEST_IMPORT_CHAT) importRecoveryFile(uri, true);
        else if (requestCode == REQUEST_IMPORT_VCF) importRecoveryFile(uri, false);
        else if (requestCode == REQUEST_EXPORT_CSV) writeExport(uri, false);
        else if (requestCode == REQUEST_EXPORT_VCF) writeExport(uri, true);
    }

    private void importCsv(Uri uri) {
        setBusy(true, "جارٍ استيراد الملف…");
        String code = defaultCode();
        executor.execute(() -> {
            try {
                byte[] bytes;
                try (InputStream in = getContentResolver().openInputStream(uri)) {
                    if (in == null) throw new IllegalStateException("تعذر فتح الملف");
                    ByteArrayOutputStream buffer = new ByteArrayOutputStream();
                    byte[] chunk = new byte[16384];
                    int read;
                    while ((read = in.read(chunk)) != -1) {
                        buffer.write(chunk, 0, read);
                        if (buffer.size() > MAX_IMPORT_BYTES) {
                            throw new IllegalStateException("الملف كبير جداً");
                        }
                    }
                    bytes = buffer.toByteArray();
                }
                List<CsvCodec.ImportRow> rows =
                        CsvCodec.mapRows(CsvCodec.parse(CsvCodec.decode(bytes)));
                if (rows.isEmpty()) {
                    mainHandler.post(() -> {
                        setBusy(false, "");
                        toast("الملف لا يحتوي على صفوف.");
                    });
                    return;
                }
                int[] result = store.importAll(rows, code);
                mainHandler.post(() -> {
                    setBusy(false, "اكتمل الاستيراد: أُضيف " + result[0]
                            + "، مكرر " + result[1] + "، غير صالح " + result[2] + ".");
                    toast("اكتمل استيراد الملف.");
                    loadReset(true);
                });
            } catch (Exception e) {
                mainHandler.post(() -> {
                    setBusy(false, "");
                    toast("تعذر قراءة CSV: " + safeMessage(e));
                });
            }
        });
    }

    private void writeExport(Uri uri, boolean vcard) {
        setBusy(true, "جارٍ التصدير…");
        executor.execute(() -> {
            try {
                List<ContactRecord> records = store.findAll();
                String content = vcard ? CsvCodec.toVCard(records) : CsvCodec.toCsv(records);
                try (OutputStream out = getContentResolver().openOutputStream(uri, "wt")) {
                    if (out == null) throw new IllegalStateException("تعذر فتح وجهة الحفظ");
                    out.write(content.getBytes(StandardCharsets.UTF_8));
                    out.flush();
                }
                mainHandler.post(() -> {
                    setBusy(false, "صُدّرت " + records.size() + " جهة اتصال.");
                    toast("تم التصدير.");
                });
            } catch (Exception e) {
                mainHandler.post(() -> {
                    setBusy(false, "");
                    toast("تعذر التصدير: " + safeMessage(e));
                });
            }
        });
    }

    // -------------------------------------------------------- recovery guide

    private View buildGuideCard() {
        LinearLayout cardLayout = new LinearLayout(this);
        cardLayout.setOrientation(LinearLayout.VERTICAL);
        cardLayout.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        cardLayout.setPadding(dp(14), dp(10), dp(14), dp(10));
        cardLayout.setBackground(shape(card, border, 14));
        TextView header = text("استرجاع أرقام الجروب من الجوال  ▾", 14, accentText, true);
        TextView body = text("١) افتح واتساب وادخل الجروب.\n"
                + "٢) من معلومات الجروب اختر «تصدير المحادثة» ثم «بدون وسائط».\n"
                + "٣) شارك الملف إلى «جهاتي» (أو احفظه واستورده من زر «استيراد»).\n"
                + "٤) راجع المعاينة واحفظ، ثم «حفظ دفعة في دفتر الهاتف».\n"
                + "تنبيه: من لم يكتب في الجروب أبداً لا يظهر رقمه في ملف التصدير.",
                13, muted, false);
        body.setPadding(0, dp(8), 0, dp(2));
        body.setVisibility(View.GONE);
        header.setOnClickListener(v -> {
            boolean show = body.getVisibility() != View.VISIBLE;
            body.setVisibility(show ? View.VISIBLE : View.GONE);
            header.setText(show
                    ? "استرجاع أرقام الجروب من الجوال  ▴"
                    : "استرجاع أرقام الجروب من الجوال  ▾");
        });
        cardLayout.addView(header);
        cardLayout.addView(body);
        return cardLayout;
    }

    // -------------------------------------------------------- recovery import

    private void showImportChoice() {
        new AlertDialog.Builder(this)
                .setTitle("استيراد")
                .setItems(new String[]{
                                "محادثة واتساب مصدّرة (txt أو zip)",
                                "ملف VCF (جهات اتصال)",
                                "ملف CSV",
                                "لصق نص واستخراج الأرقام"},
                        (dialog, which) -> {
                            if (which == 0) launchRecoveryPicker(true);
                            else if (which == 1) launchRecoveryPicker(false);
                            else if (which == 2) launchImport();
                            else showPasteImport();
                        }).show();
    }

    private void launchRecoveryPicker(boolean chat) {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_MIME_TYPES, chat
                ? new String[]{"text/plain", "application/zip",
                        "application/x-zip-compressed", "application/octet-stream"}
                : new String[]{"text/x-vcard", "text/vcard", "text/plain"});
        startActivityForResult(intent, chat ? REQUEST_IMPORT_CHAT : REQUEST_IMPORT_VCF);
    }

    /** Handles share/open intents: exported chat, VCF, or shared text. */
    private void handleIncomingIntent(Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        if (action == null || Intent.ACTION_MAIN.equals(action)) return;
        String subject = intent.getStringExtra(Intent.EXTRA_SUBJECT);
        if (Intent.ACTION_SEND.equals(action)) {
            Uri stream = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            if (stream != null) {
                importRecoveryFile(stream, subject);
                return;
            }
            String shared = intent.getStringExtra(Intent.EXTRA_TEXT);
            if (shared != null && !shared.trim().isEmpty()) {
                importRecoveryText(shared, subject);
            }
        } else if (Intent.ACTION_SEND_MULTIPLE.equals(action)) {
            ArrayList<Uri> streams = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (streams != null && !streams.isEmpty()) {
                importRecoveryFile(streams.get(0), subject);
            }
        } else if (Intent.ACTION_VIEW.equals(action) && intent.getData() != null) {
            importRecoveryFile(intent.getData(), subject);
        }
    }

    private void importRecoveryFile(Uri uri, boolean chatHint) {
        importRecoveryFile(uri, null, chatHint);
    }

    private void importRecoveryFile(Uri uri, String subject) {
        importRecoveryFile(uri, subject, null);
    }

    /**
     * Reads a picked/shared file in the background, detects its kind
     * (zip chat export, chat txt, VCF, or CSV fallback), parses it, and
     * opens the preview. Nothing is saved before the user confirms.
     */
    private void importRecoveryFile(Uri uri, String subject, Boolean chatHint) {
        setBusy(true, "جارٍ قراءة الملف وتحليله…");
        String code = defaultCode();
        executor.execute(() -> {
            try {
                byte[] bytes = readBytes(uri);
                String fileName = displayName(uri);
                String groupDefault = RecoveryImport.defaultGroupName(
                        subject != null && !subject.trim().isEmpty() ? subject : fileName);
                RecoveryImport.Result result;
                String text;
                if (isZip(bytes)) {
                    text = readChatTextFromZip(bytes);
                    if (text == null) {
                        throw new IllegalStateException(
                                "لا يوجد ملف محادثة نصي داخل هذا الـ zip");
                    }
                    result = RecoveryImport.parseWhatsAppChat(text, code);
                } else {
                    text = CsvCodec.decode(bytes);
                    String trimmed = text.trim();
                    if (trimmed.regionMatches(true, 0, "BEGIN:VCARD", 0, 11)) {
                        result = RecoveryImport.parseVcf(text, code);
                    } else if (RecoveryImport.looksLikeChatExport(text)) {
                        result = RecoveryImport.parseWhatsAppChat(text, code);
                    } else if (Boolean.FALSE.equals(chatHint)) {
                        result = RecoveryImport.parseVcf(text, code);
                    } else if (Boolean.TRUE.equals(chatHint)) {
                        throw new IllegalStateException(
                                "هذا الملف لا يبدو محادثة واتساب مصدّرة. "
                                        + "صدّر المحادثة «بدون وسائط» ثم شاركها إلى جهاتي، "
                                        + "أو جرّب «لصق نص واستخراج الأرقام».");
                    } else {
                        result = RecoveryImport.extractFromPaste(text, code);
                    }
                }
                Set<String> existing = store.existingKeys();
                mainHandler.post(() -> {
                    setBusy(false, "");
                    showImportPreview(result, groupDefault, existing, code);
                });
            } catch (Exception e) {
                mainHandler.post(() -> {
                    setBusy(false, "");
                    toast(safeMessage(e));
                });
            }
        });
    }

    private void importRecoveryText(String shared, String subject) {
        setBusy(true, "جارٍ تحليل النص…");
        String code = defaultCode();
        executor.execute(() -> {
            RecoveryImport.Result result = RecoveryImport.looksLikeChatExport(shared)
                    ? RecoveryImport.parseWhatsAppChat(shared, code)
                    : RecoveryImport.extractFromPaste(shared, code);
            Set<String> existing = store.existingKeys();
            String groupDefault = RecoveryImport.defaultGroupName(subject);
            mainHandler.post(() -> {
                setBusy(false, "");
                showImportPreview(result, groupDefault, existing, code);
            });
        });
    }

    private void showPasteImport() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        layout.setPadding(dp(20), dp(14), dp(20), dp(4));
        layout.addView(text("الصق أي نص فيه أرقام، وسيستخرج التطبيق الأرقام "
                + "الصالحة للمعاينة قبل الحفظ.", 13, muted, false), margin(0, 0, 0, 8));
        EditText paste = new EditText(this);
        paste.setTextSize(14);
        paste.setTextColor(ink);
        paste.setHintTextColor(muted);
        paste.setHint("الصق النص هنا…");
        paste.setMinLines(6);
        paste.setGravity(Gravity.TOP | Gravity.START);
        paste.setPadding(dp(13), dp(10), dp(13), dp(10));
        paste.setBackground(shape(card, border, 12));
        paste.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        layout.addView(paste, margin(0, 0, 0, 4));

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("لصق نص واستخراج الأرقام")
                .setView(layout)
                .setNegativeButton("إلغاء", null)
                .setPositiveButton("استخراج ومعاينة", null)
                .create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    String text = paste.getText().toString();
                    if (text.trim().isEmpty()) {
                        toast("الصق نصاً أولاً.");
                        return;
                    }
                    dialog.dismiss();
                    importRecoveryText(text, null);
                }));
        dialog.show();
    }

    private byte[] readBytes(Uri uri) throws Exception {
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            if (in == null) throw new IllegalStateException("تعذر فتح الملف");
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            byte[] chunk = new byte[16384];
            int read;
            while ((read = in.read(chunk)) != -1) {
                buffer.write(chunk, 0, read);
                if (buffer.size() > MAX_IMPORT_BYTES) {
                    throw new IllegalStateException("الملف كبير جداً");
                }
            }
            return buffer.toByteArray();
        }
    }

    private boolean isZip(byte[] bytes) {
        return bytes.length >= 4 && bytes[0] == 'P' && bytes[1] == 'K'
                && bytes[2] == 3 && bytes[3] == 4;
    }

    /** Returns the chat .txt content from an exported-chat zip, or null. */
    private String readChatTextFromZip(byte[] bytes) throws Exception {
        Map<String, byte[]> textEntries = new HashMap<>();
        List<String> names = new ArrayList<>();
        try (ZipInputStream zip = new ZipInputStream(
                new java.io.ByteArrayInputStream(bytes))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                names.add(entry.getName());
                if (entry.getName().toLowerCase(java.util.Locale.ROOT).endsWith(".txt")) {
                    ByteArrayOutputStream buffer = new ByteArrayOutputStream();
                    byte[] chunk = new byte[16384];
                    int read;
                    while ((read = zip.read(chunk)) != -1) {
                        buffer.write(chunk, 0, read);
                        if (buffer.size() > MAX_IMPORT_BYTES) {
                            throw new IllegalStateException("ملف المحادثة كبير جداً");
                        }
                    }
                    textEntries.put(entry.getName(), buffer.toByteArray());
                }
            }
        }
        String chosen = RecoveryImport.chooseChatEntry(names);
        if (chosen == null || !textEntries.containsKey(chosen)) return null;
        return CsvCodec.decode(textEntries.get(chosen));
    }

    private String displayName(Uri uri) {
        try (Cursor cursor = getContentResolver().query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                String name = cursor.getString(0);
                if (name != null) return name;
            }
        } catch (Exception ignored) {
            // fall through to the path
        }
        String path = uri.getLastPathSegment();
        return path == null ? "" : path;
    }

    // --------------------------------------------------------- import preview

    private void showImportPreview(RecoveryImport.Result result, String groupDefault,
                                   Set<String> existingKeys, String code) {
        if (result.candidates.isEmpty()) {
            new AlertDialog.Builder(this)
                    .setTitle("معاينة الاستيراد")
                    .setMessage("لم تُوجد أرقام قابلة للحفظ في هذا المصدر."
                            + (result.nameOnly.isEmpty() ? ""
                                    : "\nأسماء بلا رقم: " + result.nameOnly.size()
                                            + " (محفوظة عندك باسم، فلا يظهر رقمها في الملف).")
                            + "\nأسطر متجاهلة: " + result.ignoredLines)
                    .setPositiveButton("حسناً", null)
                    .show();
            return;
        }

        final List<CsvCodec.ImportRow> candidates = result.candidates;
        final boolean[] duplicate = new boolean[candidates.size()];
        final boolean[] checked = new boolean[candidates.size()];
        int newCount = 0;
        for (int i = 0; i < candidates.size(); i++) {
            String key = PhoneNumbers.canonicalKey(candidates.get(i).phone, code);
            duplicate[i] = existingKeys.contains(key);
            checked[i] = !duplicate[i];
            if (!duplicate[i]) newCount++;
        }
        final int duplicateCount = candidates.size() - newCount + result.duplicateInFile;

        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        layout.setPadding(dp(18), dp(12), dp(18), dp(4));

        TextView summary = text("أرقام جديدة: " + newCount
                + "  •  مكررة عندك: " + duplicateCount
                + "\nأسماء بلا رقم: " + result.nameOnly.size()
                + "  •  أسطر متجاهلة: " + result.ignoredLines, 13, muted, false);
        layout.addView(summary, margin(0, 0, 0, 8));

        EditText groupInput = input("اسم المجموعة أو القائمة", false);
        groupInput.setText(groupDefault == null ? "" : groupDefault);
        layout.addView(groupInput, margin(0, 0, 0, 6));

        LinearLayout selectRow = new LinearLayout(this);
        selectRow.setOrientation(LinearLayout.HORIZONTAL);
        selectRow.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        Button selectAll = smallButton("تحديد الكل");
        Button selectNone = smallButton("إلغاء التحديد");
        selectRow.addView(selectAll, wrap());
        selectRow.addView(selectNone, wrap());
        layout.addView(selectRow, margin(0, 0, 0, 4));

        ListView previewList = new ListView(this);
        previewList.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        previewList.setDivider(new ColorDrawable(border));
        previewList.setDividerHeight(1);
        PreviewAdapter previewAdapter =
                new PreviewAdapter(candidates, duplicate, checked);
        previewList.setAdapter(previewAdapter);
        previewList.setOnItemClickListener((parent, view, position, id) -> {
            if (duplicate[position]) return;
            checked[position] = !checked[position];
            previewAdapter.notifyDataSetChanged();
        });
        layout.addView(previewList, new LinearLayout.LayoutParams(-1, dp(320)));

        selectAll.setOnClickListener(v -> {
            for (int i = 0; i < checked.length; i++) checked[i] = !duplicate[i];
            previewAdapter.notifyDataSetChanged();
        });
        selectNone.setOnClickListener(v -> {
            java.util.Arrays.fill(checked, false);
            previewAdapter.notifyDataSetChanged();
        });

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("معاينة الاستيراد")
                .setView(layout)
                .setNegativeButton("إلغاء", null)
                .setPositiveButton("حفظ في جهاتي", null)
                .create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    String group = groupInput.getText().toString().trim();
                    List<CsvCodec.ImportRow> chosen = new ArrayList<>();
                    for (int i = 0; i < candidates.size(); i++) {
                        if (!checked[i] || duplicate[i]) continue;
                        CsvCodec.ImportRow row = candidates.get(i);
                        chosen.add(new CsvCodec.ImportRow(row.name, row.phone,
                                group.isEmpty() ? row.groupName : group));
                    }
                    if (chosen.isEmpty()) {
                        toast("حدّد رقماً واحداً على الأقل.");
                        return;
                    }
                    dialog.dismiss();
                    setBusy(true, "جارٍ الحفظ في جهاتي…");
                    executor.execute(() -> {
                        int[] saved = store.importAll(chosen, code);
                        mainHandler.post(() -> {
                            setBusy(false, "حُفظ في جهاتي: أُضيف " + saved[0]
                                    + "، مكرر " + saved[1]
                                    + "، غير صالح " + saved[2] + ".");
                            toast("تم الحفظ في جهاتي.");
                            if (!group.isEmpty()) selectedGroup = group;
                            loadReset(true);
                        });
                    });
                }));
        dialog.show();
    }

    private final class PreviewAdapter extends BaseAdapter {
        private final List<CsvCodec.ImportRow> rows;
        private final boolean[] duplicate;
        private final boolean[] checked;

        PreviewAdapter(List<CsvCodec.ImportRow> rows, boolean[] duplicate,
                       boolean[] checked) {
            this.rows = rows;
            this.duplicate = duplicate;
            this.checked = checked;
        }

        @Override public int getCount() { return rows.size(); }
        @Override public CsvCodec.ImportRow getItem(int position) {
            return rows.get(position);
        }
        @Override public long getItemId(int position) { return position; }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            LinearLayout row;
            CheckBox checkBox;
            TextView label;
            if (convertView == null) {
                row = new LinearLayout(MainActivity.this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(6), dp(8), dp(6), dp(8));
                checkBox = new CheckBox(MainActivity.this);
                checkBox.setClickable(false);
                checkBox.setFocusable(false);
                row.addView(checkBox, wrap());
                label = text("", 14, ink, false);
                row.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
                row.setTag(new View[]{checkBox, label});
            } else {
                row = (LinearLayout) convertView;
                View[] views = (View[]) row.getTag();
                checkBox = (CheckBox) views[0];
                label = (TextView) views[1];
            }
            CsvCodec.ImportRow item = rows.get(position);
            checkBox.setChecked(checked[position]);
            checkBox.setEnabled(!duplicate[position]);
            String display = item.name.isEmpty()
                    ? item.phone : item.name + "  •  " + item.phone;
            if (duplicate[position]) display += "  (موجود عندك)";
            label.setText(display);
            label.setTextColor(duplicate[position] ? muted : ink);
            return row;
        }
    }

    // ------------------------------------------------- batch save to phone book

    /**
     * Scope: current selection, else the selected group filter, else all.
     * Loads the records, then asks for a name prefix before touching the
     * phone address book. Contacts permission is requested only here.
     */
    private void startBatchSave() {
        final Set<Long> ids = selectionMode ? new HashSet<>(selectedIds) : null;
        final String group = selectedGroup;
        setBusy(true, "جارٍ تجهيز القائمة…");
        executor.execute(() -> {
            List<ContactRecord> records;
            if (ids != null && !ids.isEmpty()) records = store.findByIds(ids);
            else if (group != null) records = store.findByGroup(group);
            else records = store.findAll();
            mainHandler.post(() -> {
                setBusy(false, "");
                if (records.isEmpty()) {
                    toast("لا توجد جهات لحفظها في دفتر الهاتف.");
                    return;
                }
                showBatchSaveDialog(records, group);
            });
        });
    }

    private void showBatchSaveDialog(List<ContactRecord> records, String group) {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        layout.setPadding(dp(20), dp(14), dp(20), dp(4));
        layout.addView(text("سيُحفظ " + records.size() + " رقم في دفتر هاتفك، "
                + "مع تخطي الموجود مسبقاً. لن يُحذف أو يُعدّل أي جهة موجودة.\n"
                + "يحتاج التطبيق صلاحية جهات الهاتف لهذه الخطوة فقط.",
                13, muted, false), margin(0, 0, 0, 8));
        layout.addView(text("بادئة الاسم لمن بلا اسم (تُضاف بعدها آخر 4 أرقام):",
                13, ink, true), margin(0, 0, 0, 4));
        EditText prefixInput = input("مثال: اسم الجروب", false);
        prefixInput.setText(group != null && !group.isEmpty() ? group : "جهاتي");
        layout.addView(prefixInput, margin(0, 0, 0, 4));

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("حفظ دفعة في دفتر الهاتف")
                .setView(layout)
                .setNegativeButton("إلغاء", null)
                .setPositiveButton("حفظ", null)
                .create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    String prefix = prefixInput.getText().toString().trim();
                    dialog.dismiss();
                    if (hasContactsPermission()) {
                        runBatchSave(records, prefix);
                    } else {
                        pendingBatchRecords = records;
                        pendingBatchPrefix = prefix;
                        requestPermissions(new String[]{
                                        Manifest.permission.READ_CONTACTS,
                                        Manifest.permission.WRITE_CONTACTS},
                                REQUEST_BATCH_PERMISSION);
                    }
                }));
        dialog.show();
    }

    private boolean hasContactsPermission() {
        return checkSelfPermission(Manifest.permission.READ_CONTACTS)
                == PackageManager.PERMISSION_GRANTED
                && checkSelfPermission(Manifest.permission.WRITE_CONTACTS)
                == PackageManager.PERMISSION_GRANTED;
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions,
                                           int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQUEST_BATCH_PERMISSION) return;
        List<ContactRecord> records = pendingBatchRecords;
        String prefix = pendingBatchPrefix;
        pendingBatchRecords = null;
        pendingBatchPrefix = "";
        if (records == null) return;
        if (hasContactsPermission()) {
            runBatchSave(records, prefix);
        } else {
            toast("بدون صلاحية جهات الهاتف لا يمكن الحفظ في الدفتر، "
                    + "وكل شيء آخر في التطبيق يعمل كالمعتاد.");
        }
    }

    private void runBatchSave(List<ContactRecord> records, String prefix) {
        String code = defaultCode();
        setBusy(true, "جارٍ الحفظ في دفتر الهاتف… 0/" + records.size());
        executor.execute(() -> {
            int saved = 0, alreadyThere = 0, failed = 0;
            try {
                Set<String> existing = existingPhoneKeys(code);
                List<ContactRecord> toInsert = new ArrayList<>();
                for (ContactRecord record : records) {
                    String key = PhoneNumbers.canonicalKey(record.phone, code);
                    if (existing.contains(key)) {
                        alreadyThere++;
                    } else {
                        existing.add(key);
                        toInsert.add(record);
                    }
                }
                int done = alreadyThere;
                for (int start = 0; start < toInsert.size(); start += 100) {
                    List<ContactRecord> chunk = toInsert.subList(
                            start, Math.min(start + 100, toInsert.size()));
                    int[] chunkResult = insertChunk(chunk, prefix);
                    saved += chunkResult[0];
                    failed += chunkResult[1];
                    done += chunk.size();
                    final int progressDone = done;
                    mainHandler.post(() -> setBusy(true,
                            "جارٍ الحفظ في دفتر الهاتف… " + progressDone
                                    + "/" + records.size()));
                }
            } catch (Exception e) {
                failed += records.size() - saved - alreadyThere - failed;
            }
            final int finalSaved = saved;
            final int finalAlready = alreadyThere;
            final int finalFailed = failed;
            mainHandler.post(() -> {
                setBusy(false, "اكتمل الحفظ في دفتر الهاتف: حُفظ " + finalSaved
                        + "، موجود مسبقاً " + finalAlready
                        + "، فشل " + finalFailed + ".");
                toast("اكتمل الحفظ في دفتر الهاتف.");
                if (selectionMode) exitSelectionMode();
            });
        });
    }

    /** Canonical keys of every number already in the phone address book. */
    private Set<String> existingPhoneKeys(String code) {
        Set<String> keys = new HashSet<>();
        try (Cursor cursor = getContentResolver().query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                new String[]{ContactsContract.CommonDataKinds.Phone.NUMBER},
                null, null, null)) {
            if (cursor != null) {
                while (cursor.moveToNext()) {
                    String number = cursor.getString(0);
                    if (number != null && !number.trim().isEmpty()) {
                        keys.add(PhoneNumbers.canonicalKey(number, code));
                    }
                }
            }
        }
        return keys;
    }

    /** Inserts one chunk; falls back to one-by-one to count failures. */
    private int[] insertChunk(List<ContactRecord> chunk, String prefix) {
        try {
            ArrayList<ContentProviderOperation> ops = new ArrayList<>();
            for (ContactRecord record : chunk) addInsertOps(ops, record, prefix);
            getContentResolver().applyBatch(ContactsContract.AUTHORITY, ops);
            return new int[]{chunk.size(), 0};
        } catch (Exception chunkError) {
            int saved = 0, failed = 0;
            for (ContactRecord record : chunk) {
                try {
                    ArrayList<ContentProviderOperation> ops = new ArrayList<>();
                    addInsertOps(ops, record, prefix);
                    getContentResolver().applyBatch(ContactsContract.AUTHORITY, ops);
                    saved++;
                } catch (Exception singleError) {
                    failed++;
                }
            }
            return new int[]{saved, failed};
        }
    }

    private void addInsertOps(ArrayList<ContentProviderOperation> ops,
                              ContactRecord record, String prefix) {
        int rawIndex = ops.size();
        ops.add(ContentProviderOperation
                .newInsert(ContactsContract.RawContacts.CONTENT_URI)
                .withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, null)
                .withValue(ContactsContract.RawContacts.ACCOUNT_NAME, null)
                .build());
        String digits = PhoneNumbers.asciiDigits(record.phone);
        String tail = digits.length() > 4
                ? digits.substring(digits.length() - 4) : digits;
        String displayName = !record.name.isEmpty() ? record.name
                : ((prefix == null || prefix.isEmpty() ? "جهاتي" : prefix)
                        + " " + tail);
        ops.add(ContentProviderOperation
                .newInsert(ContactsContract.Data.CONTENT_URI)
                .withValueBackReference(
                        ContactsContract.Data.RAW_CONTACT_ID, rawIndex)
                .withValue(ContactsContract.Data.MIMETYPE,
                        ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE)
                .withValue(ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME,
                        displayName)
                .build());
        ops.add(ContentProviderOperation
                .newInsert(ContactsContract.Data.CONTENT_URI)
                .withValueBackReference(
                        ContactsContract.Data.RAW_CONTACT_ID, rawIndex)
                .withValue(ContactsContract.Data.MIMETYPE,
                        ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE)
                .withValue(ContactsContract.CommonDataKinds.Phone.NUMBER, record.phone)
                .withValue(ContactsContract.CommonDataKinds.Phone.TYPE,
                        ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE)
                .build());
    }

    // ---------------------------------------------------------------- settings

    private void showSettings() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        layout.setPadding(dp(20), dp(14), dp(20), dp(4));

        layout.addView(text("مفتاح الدولة الافتراضي", 15, ink, true), margin(0, 0, 0, 4));
        layout.addView(text("اختياري. عند تعيينه تُعامل الأرقام المحلية والدولية "
                + "للشخص نفسه كرقم واحد، ويعمل زر واتساب مع الأرقام المحلية. "
                + "مثال: 967 أو 966. اتركه فارغاً للإلغاء.", 13, muted, false),
                margin(0, 0, 0, 8));
        EditText codeInput = input("مثال: 967", true);
        codeInput.setText(defaultCode());
        layout.addView(codeInput, margin(0, 0, 0, 14));

        layout.addView(text("البيانات محفوظة على هذا الجهاز فقط. صلاحية جهات "
                + "الهاتف تُطلب فقط عند ضغط «حفظ دفعة في دفتر الهاتف»، "
                + "وكل شيء آخر يعمل بدونها.", 13, muted, false), margin(0, 0, 0, 14));

        Button batchSave = button(selectedGroup != null
                ? "حفظ مجموعة «" + selectedGroup + "» في دفتر الهاتف"
                : "حفظ كل الجهات في دفتر الهاتف", false);
        layout.addView(batchSave, margin(0, 0, 0, 10));

        Button deleteAll = button("حذف كل الجهات", false);
        deleteAll.setTextColor(danger);
        layout.addView(deleteAll, matchWrap());

        layout.addView(DeveloperInfo.build(this, true, ink, muted,
                chipBg, border, accentText, "Jahati"), margin(0, 18, 0, 10));

        ScrollView settingsScroll = new ScrollView(this);
        settingsScroll.addView(layout);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("الإعدادات")
                .setView(settingsScroll)
                .setNegativeButton("إغلاق", null)
                .setPositiveButton("حفظ", null)
                .create();
        deleteAll.setOnClickListener(v -> {
            dialog.dismiss();
            confirmDeleteAll();
        });
        batchSave.setOnClickListener(v -> {
            dialog.dismiss();
            startBatchSave();
        });
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    String entered = codeInput.getText().toString().trim();
                    if (!PhoneNumbers.isValidCode(entered)) {
                        toast("أدخل مفتاح دولة صحيحاً من 1 إلى 3 أرقام، أو اتركه فارغاً.");
                        return;
                    }
                    String newCode = PhoneNumbers.normalizeCode(entered);
                    String oldCode = defaultCode();
                    dialog.dismiss();
                    if (newCode.equals(oldCode)) return;
                    prefs.edit().putString(PREF_CODE, newCode).apply();
                    setBusy(true, "جارٍ توحيد الأرقام المكررة…");
                    executor.execute(() -> {
                        int merged = store.rekey(newCode);
                        mainHandler.post(() -> {
                            setBusy(false, merged > 0
                                    ? "حُفظ الإعداد ودُمج " + merged + " سجل مكرر."
                                    : "حُفظ الإعداد.");
                            loadReset(true);
                        });
                    });
                }));
        dialog.show();
    }

    private void confirmDeleteAll() {
        new AlertDialog.Builder(this)
                .setTitle("حذف كل الجهات؟")
                .setMessage("سيُحذف كل ما في الدفتر (" + countLabel(totalCount)
                        + ") نهائياً من هذا الجهاز، ولا يمكن التراجع. "
                        + "صدّر نسخة أولاً إن احتجتها.")
                .setNegativeButton("إلغاء", null)
                .setPositiveButton("حذف الكل", (dialog, which) -> {
                    setBusy(true, "جارٍ الحذف…");
                    executor.execute(() -> {
                        int deleted = store.deleteAll();
                        mainHandler.post(() -> {
                            setBusy(false, "حُذف " + deleted + " سجل.");
                            exitSelectionMode();
                            loadReset(true);
                        });
                    });
                }).show();
    }

    // ------------------------------------------------------------------ busy

    private void setBusy(boolean busy, String status) {
        progress.setVisibility(busy ? View.VISIBLE : View.GONE);
        if (status == null || status.isEmpty()) {
            statusText.setVisibility(View.GONE);
        } else {
            statusText.setText(status);
            statusText.setVisibility(View.VISIBLE);
        }
    }

    // ---------------------------------------------------------------- adapter

    private final class ContactAdapter extends BaseAdapter {
        final List<ContactRecord> items = new ArrayList<>();

        void setItems(List<ContactRecord> newItems) {
            items.clear();
            items.addAll(newItems);
            notifyDataSetChanged();
        }

        void appendItems(List<ContactRecord> more) {
            items.addAll(more);
            notifyDataSetChanged();
        }

        @Override public int getCount() { return items.size(); }
        @Override public ContactRecord getItem(int position) { return items.get(position); }
        @Override public long getItemId(int position) { return items.get(position).id; }
        @Override public boolean hasStableIds() { return true; }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            Holder holder;
            if (convertView == null) {
                holder = new Holder();
                LinearLayout row = new LinearLayout(MainActivity.this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(14), dp(11), dp(14), dp(11));

                holder.avatar = text("", 17, Color.WHITE, true);
                holder.avatar.setGravity(Gravity.CENTER);
                LinearLayout.LayoutParams avatarParams =
                        new LinearLayout.LayoutParams(dp(44), dp(44));
                avatarParams.setMargins(0, 0, dp(12), 0);
                row.addView(holder.avatar, avatarParams);

                LinearLayout texts = new LinearLayout(MainActivity.this);
                texts.setOrientation(LinearLayout.VERTICAL);
                holder.name = text("", 16, ink, true);
                holder.name.setSingleLine(true);
                holder.name.setEllipsize(android.text.TextUtils.TruncateAt.END);
                holder.phone = text("", 14, accentText, false);
                holder.phone.setTextDirection(View.TEXT_DIRECTION_LTR);
                holder.phone.setGravity(Gravity.END);
                holder.group = text("", 12, muted, false);
                holder.group.setSingleLine(true);
                holder.group.setEllipsize(android.text.TextUtils.TruncateAt.END);
                texts.addView(holder.name);
                texts.addView(holder.phone);
                texts.addView(holder.group);
                row.addView(texts, new LinearLayout.LayoutParams(0, -2, 1));

                holder.checkBox = new CheckBox(MainActivity.this);
                holder.checkBox.setClickable(false);
                holder.checkBox.setFocusable(false);
                row.addView(holder.checkBox, wrap());

                row.setTag(holder);
                convertView = row;
            } else {
                holder = (Holder) convertView.getTag();
            }

            ContactRecord record = items.get(position);
            boolean selected = selectedIds.contains(record.id);
            convertView.setBackground(shape(selected ? chipBg : card,
                    selected ? green : border, 16));
            holder.name.setText(record.name.isEmpty() ? "بدون اسم" : record.name);
            holder.phone.setText(record.phone);
            if (record.groupName.isEmpty()) {
                holder.group.setVisibility(View.GONE);
            } else {
                holder.group.setVisibility(View.VISIBLE);
                holder.group.setText(record.groupName);
            }
            holder.avatar.setText(record.name.isEmpty()
                    ? "#" : record.name.substring(0, 1));
            GradientDrawable avatarBg = new GradientDrawable();
            avatarBg.setShape(GradientDrawable.OVAL);
            avatarBg.setColor(avatarColor(record));
            holder.avatar.setBackground(avatarBg);
            holder.checkBox.setVisibility(selectionMode ? View.VISIBLE : View.GONE);
            holder.checkBox.setChecked(selected);
            return convertView;
        }

        private int avatarColor(ContactRecord record) {
            int[] palette = {
                    Color.rgb(23, 107, 91), Color.rgb(38, 120, 140),
                    Color.rgb(120, 96, 40), Color.rgb(96, 76, 140),
                    Color.rgb(150, 80, 60), Color.rgb(70, 110, 60)};
            int hash = (record.name + record.phone).hashCode();
            return palette[Math.abs(hash) % palette.length];
        }

        private final class Holder {
            TextView avatar;
            TextView name;
            TextView phone;
            TextView group;
            CheckBox checkBox;
        }
    }

    // ---------------------------------------------------------------- helpers

    private String safeMessage(Exception e) {
        String message = e.getMessage();
        return message == null || message.trim().isEmpty() ? "خطأ غير معروف" : message;
    }

    private EditText input(String hint, boolean phone) {
        EditText edit = new EditText(this);
        edit.setSingleLine(true);
        edit.setTextSize(15);
        edit.setTextColor(ink);
        edit.setHintTextColor(muted);
        edit.setHint(hint);
        edit.setPadding(dp(13), dp(10), dp(13), dp(10));
        edit.setBackground(shape(card, border, 12));
        edit.setLayoutDirection(phone ? View.LAYOUT_DIRECTION_LTR : View.LAYOUT_DIRECTION_RTL);
        if (phone) {
            edit.setTextDirection(View.TEXT_DIRECTION_LTR);
            edit.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            edit.setInputType(InputType.TYPE_CLASS_PHONE);
        } else {
            edit.setInputType(InputType.TYPE_CLASS_TEXT
                    | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        }
        return edit;
    }

    private TextView text(String value, int sizeSp, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(sizeSp);
        view.setTextColor(color);
        view.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        view.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        view.setTextDirection(View.TEXT_DIRECTION_RTL);
        if (bold) view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return view;
    }

    private Button button(String label, boolean primary) {
        Button button = new Button(this);
        button.setText(label);
        button.setTextSize(14);
        button.setAllCaps(false);
        button.setMinHeight(dp(46));
        button.setPadding(dp(14), dp(5), dp(14), dp(5));
        button.setTextColor(primary ? Color.WHITE : accentText);
        button.setBackground(shape(primary ? green : chipBg,
                primary ? green : border, 13));
        button.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        return button;
    }

    private Button smallButton(String label) {
        Button button = new Button(this);
        button.setText(label);
        button.setTextSize(13);
        button.setAllCaps(false);
        button.setMinHeight(dp(38));
        button.setPadding(dp(10), dp(2), dp(10), dp(2));
        button.setTextColor(accentText);
        button.setBackgroundColor(Color.TRANSPARENT);
        button.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        return button;
    }

    private GradientDrawable shape(int fill, int stroke, int radiusDp) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(fill);
        drawable.setCornerRadius(dp(radiusDp));
        if (stroke != fill) drawable.setStroke(dp(1), stroke);
        return drawable;
    }

    private LinearLayout.LayoutParams margin(int left, int top, int right, int bottom) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.setMargins(dp(left), dp(top), dp(right), dp(bottom));
        return params;
    }

    private LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(-1, -2);
    }

    private LinearLayout.LayoutParams wrap() {
        return new LinearLayout.LayoutParams(-2, -2);
    }

    private LinearLayout.LayoutParams weighted(float weight, int top, int end) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, weight);
        params.setMargins(0, dp(top), dp(end), 0);
        return params;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void toast(String value) {
        Toast.makeText(this, value, Toast.LENGTH_LONG).show();
    }
}
