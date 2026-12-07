package at.itarchitects.jeditfx;

import java.io.File;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.net.URI;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * macOS: receives the files the Finder or the Dock asks the application to
 * open (double click, "Open With", files dropped on the Dock icon), also the
 * ones a launch was requested for.
 * <p>
 * JavaFX does not deliver them as event: its application delegate (Glass)
 * implements {@code application:openURLs:}, which macOS prefers over
 * {@code application:openFiles:}, and only posts every URL as notification
 * {@code AWTEmbeddedEvent} (name "openURL") for an embedded AWT. This class
 * registers its own observer for that notification through the Objective-C
 * runtime (Foreign Function API). It must be installed before JavaFX starts.
 */
final class MacOpenFiles {

    private static final Logger LOG = Logger.getLogger(MacOpenFiles.class.getName());

    private static final Linker LINKER = Linker.nativeLinker();
    private static final ValueLayout.OfLong PTR = ValueLayout.JAVA_LONG;

    private static MethodHandle msgSendPP;      // id f(id, SEL)
    private static MethodHandle msgSendPPP;     // id f(id, SEL, id)
    private static MethodHandle msgSendAddObs;  // void f(id, SEL, id, SEL, id, id)
    private static Consumer<File> target;

    private MacOpenFiles() {
    }

    /**
     * Installs the observer. Files arrive on the AppKit main thread.
     *
     * @return false if not possible (then files are only opened from the
     * command line)
     */
    static boolean install(Consumer<File> receiver) {
        try {
            target = receiver;
            Arena arena = Arena.global();
            SymbolLookup objc = SymbolLookup.libraryLookup("/usr/lib/libobjc.A.dylib", arena);
            // loads the Foundation classes (NSNotificationCenter, NSString)
            SymbolLookup.libraryLookup("/System/Library/Frameworks/Foundation.framework/Foundation", arena);

            MethodHandle getClass = LINKER.downcallHandle(objc.findOrThrow("objc_getClass"),
                    FunctionDescriptor.of(PTR, PTR));
            MethodHandle selRegister = LINKER.downcallHandle(objc.findOrThrow("sel_registerName"),
                    FunctionDescriptor.of(PTR, PTR));
            MethodHandle allocPair = LINKER.downcallHandle(objc.findOrThrow("objc_allocateClassPair"),
                    FunctionDescriptor.of(PTR, PTR, PTR, PTR));
            MethodHandle registerPair = LINKER.downcallHandle(objc.findOrThrow("objc_registerClassPair"),
                    FunctionDescriptor.ofVoid(PTR));
            MethodHandle addMethod = LINKER.downcallHandle(objc.findOrThrow("class_addMethod"),
                    FunctionDescriptor.of(ValueLayout.JAVA_BOOLEAN, PTR, PTR, PTR, PTR));
            MemorySegment msgSend = objc.findOrThrow("objc_msgSend");
            msgSendPP = LINKER.downcallHandle(msgSend, FunctionDescriptor.of(PTR, PTR, PTR));
            msgSendPPP = LINKER.downcallHandle(msgSend, FunctionDescriptor.of(PTR, PTR, PTR, PTR));
            msgSendAddObs = LINKER.downcallHandle(msgSend,
                    FunctionDescriptor.ofVoid(PTR, PTR, PTR, PTR, PTR, PTR));

            // class JeditFXOpenObserver : NSObject { -(void)jeditfxOpen:(NSNotification*)n; }
            long nsObject = (long) getClass.invokeExact(cstr("NSObject", arena));
            long cls = (long) allocPair.invokeExact(nsObject, cstr("JeditFXOpenObserver", arena), 0L);
            if (cls == 0) {
                return false; // already installed
            }
            long callbackSel = sel(selRegister, "jeditfxOpen:", arena);
            MemorySegment imp = LINKER.upcallStub(
                    MethodHandles.lookup().findStatic(MacOpenFiles.class, "onNotification",
                            MethodType.methodType(void.class, long.class, long.class, long.class)),
                    FunctionDescriptor.ofVoid(PTR, PTR, PTR), arena);
            boolean added = (boolean) addMethod.invokeExact(cls, callbackSel, imp.address(),
                    cstr("v@:@", arena));
            registerPair.invokeExact(cls);
            if (!added) {
                return false;
            }
            long observer = (long) msgSendPP.invokeExact(
                    (long) msgSendPP.invokeExact(cls, sel(selRegister, "alloc", arena)),
                    sel(selRegister, "init", arena));

            long center = (long) msgSendPP.invokeExact(
                    (long) getClass.invokeExact(cstr("NSNotificationCenter", arena)),
                    sel(selRegister, "defaultCenter", arena));
            long name = nsString("AWTEmbeddedEvent", getClass, selRegister, arena);
            msgSendAddObs.invokeExact(center, sel(selRegister, "addObserver:selector:name:object:", arena),
                    observer, callbackSel, name, 0L);

            selUserInfo = sel(selRegister, "userInfo", arena);
            selObjectForKey = sel(selRegister, "objectForKey:", arena);
            selUtf8 = sel(selRegister, "UTF8String", arena);
            keyName = nsString("name", getClass, selRegister, arena);
            keyUrl = nsString("url", getClass, selRegister, arena);
            return true;
        } catch (Throwable t) {
            LOG.log(Level.WARNING, "Cannot receive open file requests of the Finder", t);
            return false;
        }
    }

    private static long selUserInfo;
    private static long selObjectForKey;
    private static long selUtf8;
    private static long keyName;
    private static long keyUrl;

    /** -(void)jeditfxOpen:(NSNotification*)notification, on the main thread. */
    private static void onNotification(long self, long cmd, long notification) {
        try {
            long info = (long) msgSendPP.invokeExact(notification, selUserInfo);
            if (info == 0 || !"openURL".equals(string((long) msgSendPPP.invokeExact(info, selObjectForKey, keyName)))) {
                return;
            }
            String url = string((long) msgSendPPP.invokeExact(info, selObjectForKey, keyUrl));
            if (url != null && url.startsWith("file:")) {
                target.accept(new File(URI.create(url)));
            }
        } catch (Throwable t) {
            // never throw into the Objective-C runtime
            LOG.log(Level.WARNING, "Open file request failed", t);
        }
    }

    private static String string(long nsString) throws Throwable {
        if (nsString == 0) {
            return null;
        }
        long utf8 = (long) msgSendPP.invokeExact(nsString, selUtf8);
        return utf8 == 0 ? null : MemorySegment.ofAddress(utf8).reinterpret(Long.MAX_VALUE).getString(0);
    }

    private static long cstr(String s, Arena arena) {
        return arena.allocateFrom(s).address();
    }

    private static long sel(MethodHandle selRegister, String name, Arena arena) throws Throwable {
        return (long) selRegister.invokeExact(cstr(name, arena));
    }

    private static long nsString(String s, MethodHandle getClass, MethodHandle selRegister, Arena arena)
            throws Throwable {
        long nsStringClass = (long) getClass.invokeExact(cstr("NSString", arena));
        return (long) msgSendPPP.invokeExact(nsStringClass, sel(selRegister, "stringWithUTF8String:", arena),
                cstr(s, arena));
    }
}
