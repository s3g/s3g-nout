package com.s3g.nout;

import android.app.AlertDialog;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;

import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

final class NoutBrowser {
    private final NoutActivity owner;

    NoutBrowser(NoutActivity owner) { this.owner = owner; }

    void library(List<NoutStore.Entry> entries, int slot) {
        LinearLayout body = owner.column();
        body.setPadding(owner.dp(18), 0, owner.dp(18), 0);
        EditText search = input("Search samples", "");
        search.setSingleLine();
        body.addView(search);
        ScrollView scroll = new ScrollView(owner);
        LinearLayout results = owner.column();
        scroll.addView(results);
        int height = Math.min(owner.dp(300), owner.getResources().getDisplayMetrics().heightPixels / 3);
        body.addView(scroll, new LinearLayout.LayoutParams(-1, height));

        AlertDialog dialog = new AlertDialog.Builder(owner)
                .setTitle("Sample library · Ring " + NoutActivity.slotName(slot))
                .setView(body)
                .setPositiveButton("Import WAVs", (ignored, which) -> owner.pickWav(true))
                .setNegativeButton("Close", null)
                .create();
        dialog.setOnDismissListener(ignored -> owner.stopPreview());
        Consumer<String> render = query -> {
            results.removeAllViews();
            for (NoutStore.Entry entry : entries) {
                if (!entry.name.toLowerCase(Locale.ROOT).contains(query)) continue;
                LinearLayout item = owner.row();
                String format = entry.channels == 1 ? "mono" : "stereo";
                String description = String.format(Locale.US, "%s\n%.1f s · %s",
                        entry.name, entry.frames / (float) entry.rate, format);
                android.widget.TextView label = owner.label(description, 13, NoutActivity.INK);
                label.setMaxLines(3);
                label.setEllipsize(android.text.TextUtils.TruncateAt.END);
                item.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
                add(item, "Load", 65, () -> { dialog.dismiss(); owner.assignSample(slot, entry); });
                add(item, "Preview", 78, () -> owner.preview(entry));
                if (!NoutActivity.isDemo(entry.id)) {
                    add(item, "Manage", 78, () -> {
                        dialog.dismiss();
                        manage(entry);
                    });
                }
                results.addView(item, new LinearLayout.LayoutParams(-1, owner.dp(54)));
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
        if (dialog.getWindow() != null) dialog.getWindow().setSoftInputMode(
                android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
    }

    private void add(LinearLayout row, String title, int width, Runnable action) {
        LinearLayout.LayoutParams cell = new LinearLayout.LayoutParams(owner.dp(width), owner.dp(44));
        cell.leftMargin = owner.dp(5);
        row.addView(owner.button(title, action), cell);
    }

    private void manage(NoutStore.Entry entry) {
        new AlertDialog.Builder(owner).setTitle(entry.name)
                .setItems(new String[]{"Rename sample", "Delete sample"}, (dialog, which) -> {
                    if (which == 0) name("Rename sample", entry.name, name -> owner.renameSample(entry, name));
                    else confirm("Delete sample?", entry.name, () -> owner.deleteSample(entry));
                })
                .setNegativeButton("Back", (dialog, which) -> owner.showLibrary())
                .show();
    }

    void projects() {
        new AlertDialog.Builder(owner).setTitle(owner.projectName())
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
        AlertDialog.Builder builder = new AlertDialog.Builder(owner)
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
        AlertDialog dialog = new AlertDialog.Builder(owner).setTitle(title).setView(wrap)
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
        new AlertDialog.Builder(owner).setTitle(title).setMessage(message)
                .setNegativeButton("Cancel", null).setPositiveButton("Delete", (dialog, which) -> action.run())
                .show();
    }

    void failure(String message) {
        new AlertDialog.Builder(owner).setTitle("NOUT").setMessage(message).setPositiveButton("OK", null).show();
    }
}
