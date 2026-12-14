package com.s3g.midixy;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.function.BiPredicate;
import java.util.function.Consumer;

/** Session history. Each entry is one completed editing gesture or command. */
final class RoutHistory<T> {
    private static final int CAPACITY = 32;
    private final Deque<T> undo = new ArrayDeque<>(), redo = new ArrayDeque<>();

    void record(T before) {
        push(undo, before);
        redo.clear();
    }

    boolean available(boolean forward) {
        return !(forward ? redo : undo).isEmpty();
    }

    T move(boolean forward, T current, BiPredicate<T, T> equivalent) {
        Deque<T> source = forward ? redo : undo;
        while (!source.isEmpty()) {
            T next = source.removeLast();
            if (equivalent.test(current, next)) continue;
            push(forward ? undo : redo, current);
            return next;
        }
        return null;
    }

    void clear() {
        undo.clear();
        redo.clear();
    }

    void forEach(Consumer<T> visit) {
        undo.forEach(visit);
        redo.forEach(visit);
    }

    private static <T> void push(Deque<T> history, T value) {
        if (history.size() == CAPACITY) history.removeFirst();
        history.addLast(value);
    }
}
