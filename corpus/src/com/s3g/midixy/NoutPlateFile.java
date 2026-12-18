package com.s3g.midixy;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.ShortBuffer;
import java.nio.file.Files;
import java.util.UUID;

/** A normal stereo PCM WAV with standard cue points and a versioned SLAB cell map. */
final class NoutPlateFile {
    private static final int MAP = 0x736c506c; // slPl

    static NoutCorpus.Source save(File library, String name, NoutCorpus field) throws IOException {
        String id = UUID.randomUUID().toString();
        File dir = new File(library,id), wav = new File(dir,"00.wav");
        if (!dir.mkdirs()) throw new IOException("Could not create transformed material");
        try {
            write(wav,field);
            return new NoutCorpus.Source(id,name,field);
        } catch (IOException failure) {
            Files.deleteIfExists(wav.toPath());
            Files.deleteIfExists(dir.toPath());
            throw failure;
        }
    }

    private static void le(DataOutputStream out, int value) throws IOException {
        out.writeInt(Integer.reverseBytes(value));
    }
    private static int le(DataInputStream in) throws IOException { return Integer.reverseBytes(in.readInt()); }

    private static void write(File wav, NoutCorpus c) throws IOException {
        int dataBytes = c.pcm.length*2, mapBytes = 16+4*(c.count+c.cells), cueBytes = 4+24*c.count;
        try (FileOutputStream file = new FileOutputStream(wav);
             DataOutputStream out = new DataOutputStream(new BufferedOutputStream(file,65536))) {
            out.writeBytes("RIFF"); le(out,36+8+mapBytes+8+cueBytes+dataBytes); out.writeBytes("WAVEfmt ");
            le(out,16); le(out,0x00020001); le(out,NoutCorpus.RATE); le(out,NoutCorpus.RATE*4);
            le(out,0x00100004);
            out.writeInt(MAP); le(out,mapBytes); le(out,1);
            le(out,(c.legacy ? 1 : 0) | (c.fixedEdgeRests ? 2 : 0));
            le(out,c.count); le(out,c.cells);
            for (int f=0; f<c.count; f++) le(out,c.length(f));
            for (int cell=0; cell<c.cells; cell++) le(out,c.neighbor(cell,0));
            out.writeBytes("cue "); le(out,cueBytes); le(out,c.count);
            for (int f=0; f<c.count; f++) {
                le(out,f+1); le(out,c.start(f)); out.writeBytes("data");
                le(out,0); le(out,0); le(out,c.start(f));
            }
            out.writeBytes("data"); le(out,dataBytes);
            byte[] bytes = new byte[65536];
            ShortBuffer samples=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer();
            for (int at=0; at<c.pcm.length; at+=samples.capacity()) {
                int take=Math.min(samples.capacity(),c.pcm.length-at);
                samples.clear(); samples.put(c.pcm,at,take);
                out.write(bytes,0,take*2);
            }
            out.flush(); file.getFD().sync();
        }
    }

    static NoutCorpus read(File wav) throws IOException {
        if (wav.length()<68) return null;
        try (DataInputStream in=new DataInputStream(new BufferedInputStream(new FileInputStream(wav),65536))) {
            if (in.readInt()!=0x52494646) return null;
            int size=le(in);
            if (in.readInt()!=0x57415645 || in.readInt()!=0x666d7420 || le(in)!=16) return null;
            int format=le(in), rate=le(in), bytesPerSecond=le(in), align=le(in);
            if (in.readInt()!=MAP) return null;
            if (size+8L!=wav.length() || format!=0x00020001 || rate!=NoutCorpus.RATE
                    || bytesPerSecond!=rate*4 || align!=0x00100004) throw invalid();
            int mapBytes=le(in), version=le(in), flags=le(in), count=le(in), cells=le(in);
            if (version!=1 || flags<0 || flags>3 || count<1 || count>128 || cells<1 || cells>128
                    || mapBytes!=16+4*(count+cells)) throw invalid();
            int[] lengths=new int[count], anchors=new int[cells];
            long frames=0;
            for (int i=0; i<count; i++) {
                lengths[i]=le(in); frames+=lengths[i];
                if (lengths[i]<2 || frames>256L*rate) throw invalid();
            }
            boolean playable=false;
            for (int i=0; i<cells; i++) {
                int f=anchors[i]=le(in);
                if (f < -1 || f>=count) throw invalid();
                playable |= f>=0;
            }
            if (!playable || in.readInt()!=0x63756520 || le(in)!=4+24*count || le(in)!=count) throw invalid();
            int frame=0;
            for (int i=0; i<count; i++) {
                if (le(in)!=i+1 || le(in)!=frame || in.readInt()!=0x64617461
                        || le(in)!=0 || le(in)!=0 || le(in)!=frame) throw invalid();
                frame+=lengths[i];
            }
            if (in.readInt()!=0x64617461 || le(in)!=frames*4) throw invalid();
            short[] pcm=new short[(int)frames*2];
            byte[] bytes=new byte[65536];
            ShortBuffer samples=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer();
            for (int at=0; at<pcm.length; at+=samples.capacity()) {
                int take=Math.min(samples.capacity(),pcm.length-at);
                in.readFully(bytes,0,2*take);
                samples.clear(); samples.get(pcm,at,take);
            }
            if (in.read()!=-1) throw invalid();
            return NoutTransform.assemble(pcm,lengths,anchors,(flags&1)!=0,(flags&2)!=0, ignored -> {});
        }
    }
    private static IOException invalid() { return new IOException("Invalid transformed plate WAV"); }
}
