package com.s3g.midixy;

import android.media.midi.MidiDevice;
import android.media.midi.MidiDeviceInfo;
import android.media.midi.MidiManager;
import android.media.midi.MidiOutputPort;
import android.media.midi.MidiReceiver;
import android.os.Bundle;
import android.os.Handler;

import java.io.Closeable;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Receives CCs from Android MIDI sources. Device and port lifecycle run on the UI handler. */
final class RoutMidiInput {
    interface Listener {
        void cc(String port, int source, int value);
        void disconnected(String port);
    }

    private final MidiManager manager;
    private final Handler handler;
    private final Listener listener;
    private final Map<Integer, Connection> connections = new HashMap<>();
    private boolean started;

    RoutMidiInput(MidiManager manager, Handler handler, Listener listener) {
        this.manager = manager;
        this.handler = handler;
        this.listener = listener;
    }

    void start() {
        started = true;
        for (MidiDeviceInfo device : manager.getDevices()) add(device);
    }

    void add(MidiDeviceInfo info) {
        if (!started || info.getOutputPortCount() == 0 || connections.containsKey(info.getId())) return;
        Connection connection = new Connection(info.getOutputPortCount());
        connections.put(info.getId(), connection);
        manager.openDevice(info, device -> {
            if (connections.get(info.getId()) != connection || device == null) {
                close(device);
                connections.remove(info.getId(), connection);
                return;
            }
            connection.device = device;
            for (int i = 0; i < connection.ports.length; i++) {
                MidiOutputPort port = device.openOutputPort(i);
                if (port == null) continue;
                Port receiver = new Port(portKey(info, i), port);
                connection.ports[i] = receiver;
                port.connect(receiver);
            }
        }, handler);
    }

    void remove(int id) {
        Connection connection = connections.remove(id);
        if (connection == null) return;
        for (Port port : connection.ports) {
            if (port == null) continue;
            port.active = false;
            close(port.output);
            listener.disconnected(port.key);
        }
        close(connection.device);
    }

    void stop() {
        started = false;
        Integer[] ids = connections.keySet().toArray(new Integer[0]);
        for (int id : ids) remove(id);
    }

    int connectedPorts() {
        int count = 0;
        for (Connection connection : connections.values()) {
            for (Port port : connection.ports) if (port != null) count++;
        }
        return count;
    }

    private static String portKey(MidiDeviceInfo info, int index) {
        Bundle properties = info.getProperties();
        String name = properties.getString(MidiDeviceInfo.PROPERTY_NAME,
                properties.getString(MidiDeviceInfo.PROPERTY_PRODUCT, "MIDI"));
        String identity = info.getType() + "/" + name
                + "/" + properties.getString(MidiDeviceInfo.PROPERTY_MANUFACTURER, "")
                + "/" + properties.getString(MidiDeviceInfo.PROPERTY_PRODUCT, "")
                + "/" + properties.getString(MidiDeviceInfo.PROPERTY_SERIAL_NUMBER, "") + "/" + index;
        UUID identifier = UUID.nameUUIDFromBytes(identity.getBytes(StandardCharsets.UTF_8));
        return name.substring(0, Math.min(name.length(), 120)) + " / PORT " + (index + 1) + " / " + identifier;
    }

    private static void close(Closeable resource) {
        if (resource == null) return;
        try {
            resource.close();
        } catch (IOException ignored) {
            // A disconnected device may already have closed its ports.
        }
    }

    private final class Port extends MidiReceiver {
        final String key;
        final MidiOutputPort output;
        final RoutModulation.CcDecoder decoder = new RoutModulation.CcDecoder();
        boolean active = true;

        Port(String key, MidiOutputPort output) {
            this.key = key;
            this.output = output;
        }

        @Override public void onSend(byte[] data, int offset, int count, long timestamp) {
            decoder.read(data, offset, count, (source, value) -> handler.post(() -> {
                if (active) listener.cc(key, source, value);
            }));
        }

        @Override public void onFlush() { decoder.reset(); }
    }

    private static final class Connection {
        final Port[] ports;
        MidiDevice device;

        Connection(int count) { ports = new Port[count]; }
    }
}
