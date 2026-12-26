package za.co.neroland.nerolink.telemetry;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import io.sentry.SentryEvent;
import io.sentry.protocol.SentryException;

/**
 * Drops crashes caused by <b>another mod's mixin</b> failing to apply (MC-NEROPOWER-1, MC-NEROEVENTS-1).
 *
 * <p>Mixins are applied when their target class is first loaded. If a Neroland class happens to be the first
 * to touch that target (for example a method reference whose signature names {@code MinecraftServer}),
 * a Neroland frame sits at the top of the stack, even though the failure belongs to the other mod. A typical
 * case is that mod's jar being built for an older Minecraft version. Nothing in Neroland caused it or can fix it.
 *
 * <p>The rule is narrow. An event is dropped only when its exception chain holds a Mixin failure
 * ({@code org.spongepowered.asm.mixin.*}) whose message names the owning mod(s) or mixin config(s), and
 * <b>none</b> of those names is a Neroland one ({@code nero*}). A failure in one of our own mixin configs, or one
 * that names no owner at all, is still reported.
 *
 * <p>One case names no owner because the JVM leaves it out (MC-NEROLAND-CORE-12). When a lambda or method
 * reference fails to link, the first call throws the whole cause chain, but every later call throws a fresh
 * {@link LinkageError} with the same message and no cause. All that is left is Fabric Loader's "Mixin
 * transformation of &lt;class&gt; failed". Such an event is dropped when the class is readable and is not one
 * that NeroLink's own mixins target ({@link #OWN_TARGETS}).
 */
final class ForeignMixinFailure {

    private static final String MIXIN_PACKAGE = "org.spongepowered.asm.mixin.";
    /** "... from mod modifiedbiomesource->@Inject::..." */
    private static final Pattern FROM_MOD = Pattern.compile("from mod ([A-Za-z0-9_.\\-]+?)(?:->|\\s|$|\\])");
    /** "... on modifiedbiomesource.mixins.json:MinecraftServerLMixin ..." */
    private static final Pattern CONFIG = Pattern.compile("([A-Za-z0-9_.\\-]+)\\.mixins?\\.json");

    /** Fabric Loader's wrapper message: "Mixin transformation of net.minecraft.Foo failed". */
    private static final Pattern TRANSFORMATION =
            Pattern.compile("Mixin transformation of ([A-Za-z0-9_.$\\-]+) failed");
    /** Obfuscated (intermediary) class names, which can't be compared with {@link #OWN_TARGETS}. */
    private static final Pattern INTERMEDIARY = Pattern.compile("(?:^|[.$])class_\\d+");

    /**
     * Every class NeroLink's own mixins target, on any loader and Minecraft version. Add the target here with each
     * new mixin; {@code ForeignMixinFailureTest} checks the common ones.
     */
    static final Set<String> OWN_TARGETS = Set.of(
            );

    private ForeignMixinFailure() {
    }

    /** True when {@code event} is another mod's mixin failing to apply, and should not be reported. */
    static boolean matches(SentryEvent event) {
        boolean foreign = false;
        boolean named = false; // the chain still holds the Mixin exception itself
        List<SentryException> exceptions = event.getExceptions();
        if (exceptions != null) {
            for (SentryException ex : exceptions) {
                String module = ex.getModule();
                String type = ex.getType();
                boolean mixin = (module != null && (module + ".").startsWith(MIXIN_PACKAGE))
                        || (type != null && type.startsWith(MIXIN_PACKAGE));
                if (mixin) {
                    named = true;
                    int verdict = owners(ex.getValue());
                    if (verdict < 0) {
                        return false; // names one of our own mixin configs: a real Neroland bug
                    }
                    foreign |= verdict > 0;
                }
            }
        }
        int depth = 0;
        for (Throwable t = event.getThrowable(), last = null; t != null && t != last && depth++ < 32;
                last = t, t = t.getCause()) {
            if (t.getClass().getName().startsWith(MIXIN_PACKAGE)) {
                named = true;
                int verdict = owners(t.getMessage());
                if (verdict < 0) {
                    return false;
                }
                foreign |= verdict > 0;
            }
        }
        return foreign || (!named && causeLostToForeignTarget(event.getThrowable()));
    }

    /**
     * True when the chain ends in a {@link LinkageError} without a cause that only says which class failed to
     * transform, and that class is not one of ours.
     */
    private static boolean causeLostToForeignTarget(Throwable thrown) {
        Throwable root = thrown;
        for (int depth = 0; root != null && root.getCause() != null && depth < 32; depth++) {
            root = root.getCause();
        }
        if (!(root instanceof LinkageError) || root.getCause() != null || root.getMessage() == null) {
            return false;
        }
        Matcher m = TRANSFORMATION.matcher(root.getMessage());
        if (!m.find()) {
            return false;
        }
        String target = m.group(1);
        return !target.startsWith("za.co.neroland.") && !INTERMEDIARY.matcher(target).find()
                && !OWN_TARGETS.contains(target);
    }

    /** -1 if the message names a Neroland owner, 1 if it names only foreign owners, 0 if it names none. */
    private static int owners(String message) {
        if (message == null || message.isEmpty()) {
            return 0;
        }
        boolean any = false;
        for (Pattern p : new Pattern[] {FROM_MOD, CONFIG}) {
            Matcher m = p.matcher(message);
            while (m.find()) {
                any = true;
                if (m.group(1).toLowerCase(Locale.ROOT).startsWith("nero")) {
                    return -1;
                }
            }
        }
        return any ? 1 : 0;
    }
}
