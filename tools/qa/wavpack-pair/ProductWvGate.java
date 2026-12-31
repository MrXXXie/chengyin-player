import java.io.*;
import java.lang.reflect.*;
import java.nio.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.CRC32;
import kotlin.jvm.functions.Function0;

/** Runs the compiled production WvPcm used by openPcmFile; only inputs are deterministic QA signals. */
public final class ProductWvGate {
    static Method open, read, close, seek, convert; static Object nativeApi, packer;
    static Constructor<?> constructor;
    static Path data, cache;
    static int pass;

    static Method method(Class<?> c, String name, Class<?>... args) throws Exception {
        Method m = c.getDeclaredMethod(name, args); m.setAccessible(true); return m;
    }
    static int fd(FileInputStream file) throws Exception {
        var field = FileDescriptor.class.getDeclaredField("fd"); field.setAccessible(true); return field.getInt(file.getFD());
    }
    static byte[] region(byte[] data, int prefix, int tail) {
        byte[] buf = new byte[prefix + data.length + tail]; Arrays.fill(buf, (byte)0x55);
        System.arraycopy(data, 0, buf, prefix, data.length); return buf;
    }
    static void run(int bits, String label, String main, String side, boolean expectPass,
                    boolean cancel, boolean offsetAndReplace) throws Exception {
        Path src=data.resolve(main+".wv"), cor=side==null?null:data.resolve(side+".wvc");
        Path mainView=null,sideView=null; long off=0,off2=0,size=Files.size(src),size2=cor==null?0:Files.size(cor);
        if (offsetAndReplace) {
            mainView=Files.createTempFile(cache,"main-",".qa");sideView=Files.createTempFile(cache,"side-",".qa");
            Files.write(mainView,region(Files.readAllBytes(src),31,13));Files.write(sideView,region(Files.readAllBytes(cor),17,9));
            src=mainView;cor=sideView;off=31;off2=17;
        }
        byte[] ref=Files.readAllBytes(data.resolve("i"+bits+".s32"));
        Object player=null; int publicBytes=0; CRC32 crc=new CRC32();
        try {
            long h; long[] props = new long[5];
            // Descriptor owners close BEFORE verification: JNI must use the duplicated bounded views.
            try(FileInputStream f=new FileInputStream(src.toFile());
                FileInputStream c=cor==null?null:new FileInputStream(cor.toFile())) {
                h=(Long)open.invoke(nativeApi,fd(f),off,size,c==null?-1:fd(c),off2,size2,props);
            }
            if(h>0) {
                var polls=new AtomicInteger();
                try {
                    player=constructor.newInstance(h,props,cache.toFile(),(Function0<Boolean>)()->cancel&&polls.incrementAndGet()>2);
                } catch(InvocationTargetException e) {
                    if(expectPass || !(e.getCause() instanceof IOException)) throw e;
                }
            }
            if (player==null) {
                if (expectPass) throw new AssertionError("unexpected early refusal code="+h);
            } else {
                if(offsetAndReplace) {
                    // Mutate both original views after verification. Public reads must still be exact.
                    Files.write(mainView,new byte[]{1,2});Files.write(sideView,new byte[]{3});
                }
                var buf=ByteBuffer.allocateDirect(1031);
                for(;;) {
                    buf.clear();int n=(Integer)read.invoke(player,buf,buf.capacity());
                    if(n<0) break;
                    publicBytes+=n;
                    if(!expectPass) throw new AssertionError(label+" leaked first "+n+" bytes");
                    if(n==0 || n%8!=0 || n!=buf.position() || publicBytes>ref.length) throw new AssertionError("count");
                    // Exercise the same packing entry point as the real USB worker. Neither the
                    // packed source-width slot nor a permitted wider slot may drop low bits.
                    for (int slot=bits/8;slot<=4;slot++) {
                        ByteBuffer wire=ByteBuffer.allocateDirect(n);
                        convert.invoke(packer,buf.duplicate(),n/8,player,slot,wire);
                        if(wire.position()!=n/4*slot) throw new AssertionError("wire count");
                        int offset=publicBytes-n;
                        for(int i=0;i<n/4;i++) for(int k=0;k<slot;k++) {
                            int wanted=k<slot-bits/8?0:ref[offset+i*4+(4-slot)+k];
                            if(wire.get(i*slot+k)!=wanted) throw new AssertionError("wire bytes slot="+slot);
                        }
                    }
                    byte[] got=new byte[n];buf.flip();buf.get(got);crc.update(got);
                    if(Arrays.mismatch(got,0,n,ref,publicBytes-n,publicBytes)!=-1) throw new AssertionError("wrong PCM");
                }
                if(publicBytes!=ref.length) throw new AssertionError("short");
                if(side!=null) {
                    long frame=4091; if(!(Boolean)seek.invoke(player,frame) || (Boolean)seek.invoke(player,4097L)) throw new AssertionError("seek");
                    buf.clear();buf.position(3);buf.limit(117);int n=(Integer)read.invoke(player,buf,107);
                    if(n!=40 || buf.position()!=43 || buf.limit()!=117) throw new AssertionError("bounded read");
                    for(int i=0;i<n;i++) if(buf.get(3+i)!=ref[(int)frame*8+i]) throw new AssertionError("seek bytes");
                    if(!(Boolean)seek.invoke(player,0L)) throw new AssertionError("seek start");
                }
            }
        } finally {
            if (player!=null) close.invoke(player);
            if(mainView!=null) Files.deleteIfExists(mainView);
            if(sideView!=null) Files.deleteIfExists(sideView);
        }
        try(var paths=Files.list(cache)) { if(paths.findAny().isPresent()) throw new AssertionError("leaked cache"); }
        if(expectPass!=(publicBytes!=0)) throw new AssertionError(label);
        System.out.printf("PASS S%d %s publicFrames=%d s32crc=%08x%n",bits,label,publicBytes/8,crc.getValue());pass++;
    }
    public static void main(String[] args)throws Exception {
        System.load(Path.of(args[0]).toAbsolutePath().toString());
        data=Path.of(args[1]); cache=Files.createDirectories(Path.of(args[2]));
        Class<?> n=Class.forName("dev.localaudio.player.audio.WavPackNative");
        Class<?> p=Class.forName("dev.localaudio.player.audio.UsbDirectPlayer$WvPcm");
        nativeApi=n.getField("INSTANCE").get(null);
        open=method(n,"open",int.class,long.class,long.class,int.class,long.class,long.class,long[].class);
        constructor=p.getDeclaredConstructor(long.class,long[].class,File.class,Function0.class);constructor.setAccessible(true);
        Class<?> play=Class.forName("dev.localaudio.player.audio.UsbDirectPlayer$Playback");
        var field=play.getDeclaredField("Companion");field.setAccessible(true);packer=field.get(null);
        convert=method(packer.getClass(),"convertToWire",ByteBuffer.class,int.class,
            Class.forName("dev.localaudio.player.audio.UsbDirectPlayer$PcmSource"),int.class,ByteBuffer.class);
        read=method(p,"read",ByteBuffer.class,int.class);close=method(p,"close");seek=method(p,"seekToFrame",long.class);
        for(int bits:new int[]{16,24,32}) {
            String k="i"+bits;
            run(bits,"pure",k+"-pure",null,true,false,false);
            run(bits,"correct tagged",k+"-tag",k+"-tag",true,false,false);
            run(bits,"same-spec swapped tagged",k+"-tag",k+"-alt-tag",false,false,false);
            run(bits,"missing digest correct pair",k,k,false,false,false);
            run(bits,"original swapped untagged",k,k+"-alternate",false,false,false);
            run(bits,"missing side",k+"-tag",null,false,false,false);
            run(bits,"cancel mid-check",k+"-tag",k+"-tag",false,true,false);
            for(String x:List.of("truncated-first","truncated-last","late-corrupt")) run(bits,x,k+"-tag",k+"-"+x,false,false,false);
            run(bits,"bounded provider views then source changed",k+"-tag",k+"-tag",true,false,true);
        }
        System.out.println("Product WvPcm checks="+pass);
    }
}
