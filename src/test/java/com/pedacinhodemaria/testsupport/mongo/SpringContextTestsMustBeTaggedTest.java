package com.pedacinhodemaria.testsupport.mongo;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Tags;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.lang.annotation.Annotation;
import java.lang.reflect.AnnotatedElement;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Política: todo teste que sobe um contexto Spring COMPLETO (e portanto pode exigir banco) precisa estar
 * marcado com @Tag("mongo-integration"), que o Surefire exclui por padrão. Este teste falha se alguém
 * adicionar um @SpringBootTest ou @DataMongoTest sem a marca. É uma barreira de processo: as barreiras
 * técnicas (pom.xml, script, customizador do TestContext) valem independentemente dela.
 * Java puro: lê as classes compiladas por reflexão, sem inicializá-las.
 */
class SpringContextTestsMustBeTaggedTest {

    static final String TAG = "mongo-integration";

    private static final Set<String> FULL_CONTEXT_ANNOTATIONS = Set.of(
            "org.springframework.boot.test.context.SpringBootTest",
            "org.springframework.boot.test.autoconfigure.data.mongo.DataMongoTest");

    @Test
    void everyTestThatBootsAFullContextIsTaggedMongoIntegration() throws Exception {
        Path root = Path.of("target", "test-classes");
        assumeTrue(Files.isDirectory(root), "target/test-classes não existe (compile os testes primeiro)");

        ClassLoader loader = getClass().getClassLoader();
        List<String> untagged = new ArrayList<>();
        List<Path> classFiles;
        try (Stream<Path> files = Files.walk(root)) {
            classFiles = files.filter(p -> p.toString().endsWith(".class")).toList();
        }
        for (Path file : classFiles) {
            String name = root.relativize(file).toString()
                    .replace(File.separatorChar, '.')
                    .replaceAll("\\.class$", "");
            Class<?> type;
            try {
                type = Class.forName(name, false, loader);
            } catch (ClassNotFoundException | LinkageError ex) {
                continue;
            }
            if (isAnnotatedWith(type, FULL_CONTEXT_ANNOTATIONS, new HashSet<>()) && !tagsOf(type).contains(TAG)) {
                untagged.add(name);
            }
        }
        assertThat(untagged)
                .as("testes com contexto completo sem @Tag(\"%s\")", TAG)
                .isEmpty();
    }

    private static boolean isAnnotatedWith(AnnotatedElement element, Set<String> names, Set<Class<?>> seen) {
        for (Annotation annotation : element.getAnnotations()) {
            Class<? extends Annotation> type = annotation.annotationType();
            if (names.contains(type.getName())) {
                return true;
            }
            if (seen.add(type) && isAnnotatedWith(type, names, seen)) {
                return true;
            }
        }
        return false;
    }

    private static Set<String> tagsOf(AnnotatedElement element) {
        Set<String> tags = new HashSet<>();
        collectTags(element, tags, new HashSet<>());
        return tags;
    }

    private static void collectTags(AnnotatedElement element, Set<String> tags, Set<Class<?>> seen) {
        for (Annotation annotation : element.getAnnotations()) {
            if (annotation instanceof Tag tag) {
                tags.add(tag.value());
            } else if (annotation instanceof Tags container) {
                for (Tag tag : container.value()) {
                    tags.add(tag.value());
                }
            }
            Class<? extends Annotation> type = annotation.annotationType();
            if (seen.add(type)) {
                collectTags(type, tags, seen);
            }
        }
    }
}
