package com.anontokyo.perkflow.test.web;

import org.junit.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ActiveSpecLinksTest {
    private static final Pattern LINK = Pattern.compile("\\]\\(([^\\s)]+)\\)");

    @Test
    public void activeDocsAndSpecsLinkToExistingFiles() throws IOException {
        List<Path> pages = new ArrayList<>();
        try (Stream<Path> topDocs = Files.list(Paths.get("../docs"))) {
            List<Path> docPages = topDocs.filter(path -> Files.isRegularFile(path) && path.toString().endsWith(".md"))
                    .collect(Collectors.toList());
            assertFalse("现行文档未找到", docPages.isEmpty());
            pages.addAll(docPages);
        }
        pages.add(Paths.get("../README.md"));
        pages.add(Paths.get("../AGENTS.md"));
        pages.add(Paths.get("../doc/performance/README.md"));

        for (Path page : pages) {
            assertTrue("现行文档缺失: " + page, Files.exists(page));
            Matcher links = LINK.matcher(new String(Files.readAllBytes(page), StandardCharsets.UTF_8));
            while (links.find()) {
                String target = links.group(1).split("#", 2)[0];
                if (target.isEmpty() || target.contains("://")) continue;
                assertTrue(page + " 引用了不存在的路径 " + target, Files.exists(page.getParent().resolve(target)));
            }
        }
    }
}
