package za.co.neroland.nerolink.telemetry;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import io.sentry.SentryEvent;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;

/** Which mixin crashes the telemetry filter drops as another mod's, and which it still reports. */
class ForeignMixinFailureTest {

    private static final String WORLD_LIST =
            "net.minecraft.client.gui.screens.worldselection.WorldSelectionList$WorldListEntry";

    private static String failed(String target) {
        return "java.lang.RuntimeException: Mixin transformation of " + target + " failed";
    }

    /** What the JVM throws on every call after the first: the message is kept, the cause is not. */
    private static SentryEvent relinked(String target) {
        return new SentryEvent(new RuntimeException("mouseClicked event handler",
                new BootstrapMethodError(failed(target))));
    }

    @Test
    void dropsAForeignTargetWhoseCauseTheJvmLeftOut() {
        assertTrue(ForeignMixinFailure.matches(relinked(WORLD_LIST)));
    }

    @Test
    void reportsEveryTargetOfOurOwnMixins() {
        for (String target : ForeignMixinFailure.OWN_TARGETS) {
            assertFalse(ForeignMixinFailure.matches(relinked(target)), target);
        }
        assertFalse(ForeignMixinFailure.matches(relinked("za.co.neroland.nerolink.Example")));
    }

    @Test
    void reportsATargetItCannotRead() {
        assertFalse(ForeignMixinFailure.matches(relinked("net.minecraft.class_528$class_4272")));
    }

    @Test
    void reportsWhenACauseIsStillThere() {
        BootstrapMethodError error = new BootstrapMethodError(failed(WORLD_LIST), new IllegalStateException("ours"));
        assertFalse(ForeignMixinFailure.matches(new SentryEvent(error)));
    }

    @Test
    void reportsOtherLinkageErrors() {
        assertFalse(ForeignMixinFailure.matches(new SentryEvent(new NoSuchMethodError("foo()V"))));
        assertFalse(ForeignMixinFailure.matches(new SentryEvent()));
    }

    /** A new common mixin must add its target to {@link ForeignMixinFailure#OWN_TARGETS}. */
    @Test
    void ownTargetsCoverTheCommonMixins() throws IOException {
        JsonObject config = JsonParser.parseString(
                new String(resource("nerolink-common.mixins.json"), StandardCharsets.UTF_8)).getAsJsonObject();
        String mixinPackage = config.get("package").getAsString().replace('.', '/') + "/";
        List<String> names = new ArrayList<>();
        for (String side : new String[] {"mixins", "client"}) {
            for (JsonElement name : config.getAsJsonArray(side)) {
                names.add(name.getAsString());
            }
        }
        for (String name : names) {
            ClassNode node = new ClassNode();
            new ClassReader(resource(mixinPackage + name.replace('.', '/') + ".class"))
                    .accept(node, ClassReader.SKIP_CODE);
            List<String> targets = targets(node);
            assertFalse(targets.isEmpty(), name);
            for (String target : targets) {
                assertTrue(ForeignMixinFailure.OWN_TARGETS.contains(target), name + " targets " + target);
            }
        }
    }

    private static List<String> targets(ClassNode node) {
        List<String> targets = new ArrayList<>();
        for (AnnotationNode annotation : node.invisibleAnnotations) {
            if (!annotation.desc.equals("Lorg/spongepowered/asm/mixin/Mixin;")) {
                continue;
            }
            for (int i = 0; i < annotation.values.size(); i += 2) {
                if (annotation.values.get(i).equals("value") || annotation.values.get(i).equals("targets")) {
                    for (Object value : (List<?>) annotation.values.get(i + 1)) {
                        targets.add(value instanceof Type type ? type.getClassName()
                                : value.toString().replace('/', '.'));
                    }
                }
            }
        }
        return targets;
    }

    private static byte[] resource(String path) throws IOException {
        try (InputStream in = ForeignMixinFailureTest.class.getClassLoader().getResourceAsStream(path)) {
            assertNotNull(in, path);
            return in.readAllBytes();
        }
    }
}
