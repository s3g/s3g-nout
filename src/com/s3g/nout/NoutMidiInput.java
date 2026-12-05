package com.s3g.nout;

import android.content.Context;
import android.media.midi.MidiDevice;
import android.media.midi.MidiDeviceInfo;
import android.media.midi.MidiManager;
import android.media.midi.MidiOutputPort;
import android.media.midi.MidiReceiver;
import android.os.Handler;
import android.os.Looper;

import java.io.IOException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.function.IntConsumer;

/** Brings Android MIDI input onto the UI thread without scheduling a task for every CC. */
final class NoutMidiInput {
    static final int CC_KEYS = 16 * 128;
    interface Cc { void accept(int key, int value); }
    private final MidiManager manager;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Map<Integer, Connection> connections = new HashMap<>();
    private final Object lock = new Object();
    private final int[] pending = new int[CC_KEYS], keys = new int[CC_KEYS];
    private final int[] batchKeys = new int[CC_KEYS], batchValues = new int[CC_KEYS];
    private final Cc receive;
    private final IntConsumer status;
    private final Runnable deliver = this::deliver;
    private volatile boolean started;
    private int next;
    private final MidiManager.DeviceCallback callback = new MidiManager.DeviceCallback() {
        @Override public void onDeviceAdded(MidiDeviceInfo device) { connect(device); }
        @Override public void onDeviceRemoved(MidiDeviceInfo device) {
            Connection connection = connections.remove(device.getId());
            if (connection != null) connection.close();
            report();
        }
    };

    NoutMidiInput(Context context, Cc receive, IntConsumer status) {
        manager = context.getSystemService(MidiManager.class);
        this.receive = receive;
        this.status = status;
        Arrays.fill(pending, -1);
    }

    @SuppressWarnings("deprecation")
    void start() {
        if (started) return;
        if (manager == null) {
            status.accept(-1);
            return;
        }
        started = true;
        manager.registerDeviceCallback(callback, ui);
        for (MidiDeviceInfo info : manager.getDevices()) connect(info);
        report();
    }

    void stop() {
        if (!started) return;
        started = false;
        manager.unregisterDeviceCallback(callback);
        for (Connection connection : connections.values()) connection.close();
        connections.clear();
        synchronized (lock) {
            ui.removeCallbacks(deliver);
            Arrays.fill(pending, -1);
            next = 0;
        }
        report();
    }

    private void connect(MidiDeviceInfo info) {
        if (!started || info.getOutputPortCount() == 0 || connections.containsKey(info.getId())) return;
        Connection connection = new Connection(info.getOutputPortCount());
        connections.put(info.getId(), connection);
        manager.openDevice(info, device -> {
            if (!started || connections.get(info.getId()) != connection || device == null) {
                close(device);
                connections.remove(info.getId(), connection);
                report();
                return;
            }
            connection.device = device;
            for (int index = 0; index < connection.ports.length; index++) {
                MidiOutputPort port = device.openOutputPort(index);
                if (port == null) continue;
                connection.ports[index] = port;
                Reader reader = new Reader((key, value) -> enqueue(connection, key, value));
                port.connect(new MidiReceiver() {
                    @Override public void onSend(byte[] data, int offset, int count, long timestamp) {
                        reader.accept(data, offset, count);
                    }
                    @Override public void onFlush() { reader.reset(); }
                });
            }
            report();
        }, ui);
    }

    private void report() {
        int count = 0;
        for (Connection connection : connections.values()) {
            for (MidiOutputPort port : connection.ports) if (port != null) count++;
        }
        status.accept(count);
    }

    private void enqueue(Connection source, int key, int value) {
        synchronized (lock) {
            if (!started || !source.open) return;
            boolean empty = next == 0;
            if (pending[key] < 0) keys[next++] = key;
            pending[key] = value;
            if (empty) ui.post(deliver);
        }
    }

    private void deliver() {
        int size;
        synchronized (lock) {
            size = next;
            for (int i = 0; i < size; i++) {
                int key = keys[i];
                batchKeys[i] = key;
                batchValues[i] = pending[key];
                pending[key] = -1;
            }
            next = 0;
        }
        for (int i = 0; i < size; i++) receive.accept(batchKeys[i], batchValues[i]);
    }

    private static final class Connection {
        final MidiOutputPort[] ports;
        MidiDevice device;
        volatile boolean open = true;
        Connection(int size) { ports = new MidiOutputPort[size]; }
        void close() {
            open = false;
            for (MidiOutputPort port : ports) NoutMidiInput.close(port);
            NoutMidiInput.close(device);
        }
    }

    private static void close(java.io.Closeable resource) {
        if (resource == null) return;
        try { resource.close(); } catch (IOException ignored) { }
    }

    /** Carries running status and a split CC across receive calls. */
    static final class Reader {
        private final Cc receive;
        private int status, cc = -1;

        Reader(Cc receive) { this.receive = receive; }
        synchronized void reset() { status = 0; cc = -1; }

        synchronized void accept(byte[] data, int offset, int count) {
            for (int i = offset; i < offset + count; i++) {
                int value = data[i] & 255;
                if (value >= 0xf8) continue;
                if (value >= 0x80) {
                    status = value;
                    cc = -1;
                } else if ((status & 0xf0) == 0xb0) {
                    if (cc < 0) cc = value;
                    else {
                        if (cc < 120) receive.accept((status & 15) * 128 + cc, value);
                        cc = -1;
                    }
                }
            }
        }
    }
}
