package com.s3g.nout;

import android.app.AlertDialog;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.Menu;
import android.widget.Button;
import android.widget.PopupMenu;
import android.widget.ListView;

import java.util.function.IntConsumer;

final class NoutDropdown {
    final Button button;
    private final NoutActivity owner;
    private final String label;
    private final String[] choices;
    private final IntConsumer choose;
    private int selected = -1;

    NoutDropdown(NoutActivity owner, String label, String[] choices, IntConsumer choose) {
        this.owner = owner;
        this.label = label;
        this.choices = choices;
        this.choose = choose;
        button = owner.button("", this::show);
        set(0);
    }

    void set(int index) {
        if (selected == index) return;
        selected = index;
        button.setText(choices[index] + " ▾");
        button.setContentDescription(label + ", " + choices[index]);
    }

    private void show() {
        if (owner.controllerClicking()) {
            showControllerChoices();
            return;
        }
        PopupMenu popup = new PopupMenu(button.getContext(), button, Gravity.END);
        Menu menu = popup.getMenu();
        for (int index = 0; index < choices.length; index++) {
            menu.add(Menu.NONE, index, index, choices[index]);
        }
        menu.setGroupCheckable(Menu.NONE, true, true);
        menu.getItem(selected).setChecked(true);
        popup.setOnMenuItemClickListener(item -> {
            int index = item.getItemId();
            if (index != selected) choose.accept(index);
            return true;
        });
        popup.show();
    }

    private void showControllerChoices() {
        AlertDialog dialog = owner.alert().setTitle(label)
                .setSingleChoiceItems(choices, selected, (window, index) -> {
                    window.dismiss();
                    if (index != selected) choose.accept(index);
                }).create();
        dialog.setOnKeyListener((window, code, event) -> {
            if (owner.handleThorTransport(event)) return true;
            if (code != KeyEvent.KEYCODE_BUTTON_SELECT) return false;
            if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                ListView list = dialog.getListView();
                int index = list.getSelectedItemPosition();
                if (index < 0) index = selected;
                list.performItemClick(list.getSelectedView(), index, list.getItemIdAtPosition(index));
            }
            return true;
        });
        dialog.show();
        ListView list = dialog.getListView();
        list.setFocusableInTouchMode(true);
        list.requestFocus();
        list.setSelection(selected);
    }
}
