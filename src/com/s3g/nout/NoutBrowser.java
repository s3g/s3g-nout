package com.s3g.nout;

import android.app.AlertDialog;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

final class NoutBrowser {
    private final NoutActivity owner;

    NoutBrowser(NoutActivity owner) { this.owner = owner; }

    void library(List<NoutStore.Entry> entries) {
        if (owner.thorBuild()) {
            new NoutSoundBrowser(owner, entries, this::manage).show();
            return;
        }
        LinearLayout body = owner.column();
        body.setPadding(owner.dp(18), 0, owner.dp(18), 0);
        EditText search = input("Search samples", "");
        search.setSingleLine();
        body.addView(search);
        ScrollView scroll = new ScrollView(owner);
        LinearLayout results = owner.column();
        scroll.addView(results);
        DisplayMetrics display = owner.getResources().getDisplayMetrics();
        int height = Math.min(owner.dp(360), display.heightPixels * 2 / 5);
        int width = Math.min(owner.dp(680), display.widthPixels - owner.dp(32));
        boolean inline = width >= owner.dp(560);
        body.addView(scroll, new LinearLayout.LayoutParams(-1, height));
        TextView status = owner.label("", 13, NoutActivity.ACTIVE);
        status.setSingleLine();
        status.setEllipsize(android.text.TextUtils.TruncateAt.END);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setVisibility(View.GONE);
        body.addView(status, new LinearLayout.LayoutParams(-1, owner.dp(28)));

        AlertDialog dialog = owner.alert()
                .setTitle("Sample library")
                .setView(body)
                .setPositiveButton("Import WAVs", (ignored, which) -> owner.pickWav(true))
                .setNegativeButton("Close", null)
                .create();
        dialog.setOnDismissListener(ignored -> owner.stopPreview());
        Consumer<String> render = query -> {
            results.removeAllViews();
            for (NoutStore.Entry entry : entries) {
                if (!entry.name.toLowerCase(Locale.ROOT).contains(query)) continue;
                LinearLayout item = owner.column();
                item.setPadding(0, 0, 0, owner.dp(4));
                LinearLayout info = owner.row();
                String format = entry.channels == 1 ? "mono" : "stereo";
                String description = String.format(Locale.US, "%s\n%.1f s · %s",
                        entry.name, entry.frames / (float) entry.rate, format);
                TextView label = owner.label(description, 13, NoutActivity.INK);
                label.setMaxLines(3);
                label.setEllipsize(android.text.TextUtils.TruncateAt.END);
                info.addView(label, new LinearLayout.LayoutParams(0, -2, 1));

                LinearLayout rings = inline ? info : owner.row();
                for (int ring = 0; ring < NoutEngine.COUNT; ring++) {
                    int slot = ring;
                    String name = NoutActivity.slotName(slot);
                    Button load = add(rings, name, 44, () -> owner.assignSample(slot, entry, message -> {
                        status.setText(message);
                        status.setVisibility(View.VISIBLE);
                    }));
                    load.setTextColor(NoutDeck.COLORS[slot]);
                    load.setContentDescription("Load " + entry.name + " on ring " + name);
                }
                add(info, "Preview", 72, () -> owner.preview(entry));
                if (!NoutActivity.isDemo(entry.id)) {
                    add(info, "Manage", 72, () -> {
                        dialog.dismiss();
                        manage(entry);
                    });
                }
                item.addView(info, new LinearLayout.LayoutParams(-1, -2));
                if (!inline) {
                    rings.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
                    item.addView(rings, new LinearLayout.LayoutParams(-1, -2));
                }
                results.addView(item, new LinearLayout.LayoutParams(-1, -2));
            }
            if (results.getChildCount() == 0) results.addView(owner.label("No matching samples", 14, NoutActivity.MUTED));
        };
        render.accept("");
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) {
                render.accept(text.toString().trim().toLowerCase(Locale.ROOT));
            }
            @Override public void afterTextChanged(Editable text) { }
        });
        body.setFocusableInTouchMode(true);
        body.requestFocus();
        dialog.show();
        Window window = dialog.getWindow();
        if (window != null) {
            window.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        }
    }

    private Button add(LinearLayout row, String title, int width, Runnable action) {
        LinearLayout.LayoutParams cell = new LinearLayout.LayoutParams(owner.dp(width), owner.dp(44));
        cell.leftMargin = owner.dp(5);
        Button button = owner.button(title, action);
        row.addView(button, cell);
        return button;
    }

    private void manage(NoutStore.Entry entry) {
        owner.alert().setTitle(entry.name)
                .setItems(new String[]{"Rename sample", "Delete sample"}, (dialog, which) -> {
                    if (which == 0) name("Rename sample", entry.name, name -> owner.renameSample(entry, name));
                    else confirm("Delete sample?", entry.name, () -> owner.deleteSample(entry));
                })
                .setNegativeButton("Back", (dialog, which) -> owner.showLibrary())
                .show();
    }

    void projects() {
        owner.alert().setTitle(owner.projectName())
                .setItems(new String[]{"New project", "Save project", "Save as", "Open project", "Delete project"},
                        (dialog, which) -> {
                            switch (which) {
                                case 0: owner.leaveDraft(() -> owner.openProject(null)); break;
                                case 1: owner.saveProject(false, null); break;
                                case 2: owner.saveProject(true, null); break;
                                case 3: owner.showProjects(false); break;
                                case 4: owner.showProjects(true); break;
                                default: break;
                            }
                        })
                .setNegativeButton("Close", null)
                .show();
    }

    void projects(List<NoutStore.Project> projects, boolean deleting) {
        AlertDialog.Builder builder = owner.alert()
                .setTitle(deleting ? "Delete project" : "Open project")
                .setNegativeButton("Back", (dialog, which) -> projects());
        if (projects.isEmpty()) builder.setMessage("No saved projects");
        else {
            String[] names = new String[projects.size()];
            for (int i = 0; i < names.length; i++) names[i] = projects.get(i).name;
            builder.setItems(names, (dialog, which) -> {
                NoutStore.Project project = projects.get(which);
                if (deleting) {
                    String message = project.name + "\nThe audio stays in the sample library.";
                    if (owner.isCurrentProject(project)) message += "\nThe open session stays as an unsaved draft.";
                    confirm("Delete project?", message, () -> owner.deleteProject(project));
                } else owner.leaveDraft(() -> owner.openProject(project.id));
            });
        }
        builder.show();
    }

    void name(String title, String initial, Consumer<String> apply) {
        EditText edit = input("Name", initial);
        edit.selectAll();
        LinearLayout wrap = owner.column();
        wrap.setPadding(owner.dp(24), 0, owner.dp(24), 0);
        wrap.addView(edit, new ViewGroup.LayoutParams(-1, -2));
        AlertDialog dialog = owner.alert().setTitle(title).setView(wrap)
                .setPositiveButton("Save", null).setNegativeButton("Cancel", null).create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            String value = edit.getText().toString().trim();
            if (value.isEmpty()) { edit.setError("Enter a name"); return; }
            dialog.dismiss();
            apply.accept(value);
        }));
        dialog.show();
    }

    private EditText input(String hint, String initial) {
        EditText edit = new EditText(owner);
        edit.setSingleLine(true);
        edit.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(96)});
        edit.setHint(hint);
        edit.setText(initial);
        return edit;
    }

    void confirm(String title, String message, Runnable action) {
        owner.alert().setTitle(title).setMessage(message)
                .setNegativeButton("Cancel", null).setPositiveButton("Delete", (dialog, which) -> action.run())
                .show();
    }

    void failure(String message) {
        owner.alert().setTitle("NOUT").setMessage(message).setPositiveButton("OK", null).show();
    }
}
