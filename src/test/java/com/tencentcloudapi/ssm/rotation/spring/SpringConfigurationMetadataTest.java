package com.tencentcloudapi.ssm.rotation.spring;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.Test;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class SpringConfigurationMetadataTest {

    @Test
    public void metadataDocumentsNewPropertiesAndRejectsInternalCompatibilityKeys() throws Exception {
        InputStream input = getClass().getClassLoader()
                .getResourceAsStream("META-INF/spring-configuration-metadata.json");
        assertNotNull("Spring configuration metadata must be packaged", input);

        Set<String> names = new HashSet<String>();
        Map<String, JsonObject> metadata = new HashMap<String, JsonObject>();
        try (InputStreamReader reader = new InputStreamReader(input, StandardCharsets.UTF_8)) {
            JsonObject root = JsonParser.parseReader(reader).getAsJsonObject();
            JsonArray properties = root.getAsJsonArray("properties");
            for (JsonElement property : properties) {
                JsonObject item = property.getAsJsonObject();
                String name = item.get("name").getAsString();
                names.add(name);
                metadata.put(name, item);
            }
        }

        assertTrue(names.contains("ssm.rotation.credential.sts-endpoint"));
        assertTrue(names.contains("ssm.rotation.datasource.db.type"));
        assertTrue(names.contains("ssm.rotation.datasource.db.jdbc-properties"));
        assertTrue(names.contains("ssm.rotation.datasource.rotation.validation-timeout-ms"));
        assertTrue(names.contains("ssm.rotation.datasource.rotation.drain-timeout-ms"));
        assertFalse(names.contains("ssm.rotation.datasource.db.port-explicitly-set"));
        assertErrorLevel(metadata, "ssm.rotation.datasource.druid.k-n-o-w-n-f-i-e-l-d-s");
        assertErrorLevel(metadata, "ssm.rotation.datasource.hikari.k-n-o-w-n-f-i-e-l-d-s");
        assertErrorLevel(metadata, "ssm.rotation.datasource.dbcp.k-n-o-w-n-f-i-e-l-d-s");
    }

    private static void assertErrorLevel(Map<String, JsonObject> metadata, String name) {
        JsonObject item = metadata.get(name);
        assertNotNull(item);
        assertEquals("error", item.getAsJsonObject("deprecation").get("level").getAsString());
    }
}
