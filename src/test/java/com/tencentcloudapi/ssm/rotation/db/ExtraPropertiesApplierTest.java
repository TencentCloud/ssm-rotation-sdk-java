package com.tencentcloudapi.ssm.rotation.db;

import org.junit.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class ExtraPropertiesApplierTest {

    @Test
    public void convertsSupportedScalarTypes() {
        TestTarget target = new TestTarget();
        Map<String, Object> properties = new HashMap<String, Object>();
        properties.put("intValue", "42");
        properties.put("longValue", "123456789");
        properties.put("booleanValue", "true");
        properties.put("doubleValue", "3.14");
        properties.put("stringValue", "hello");

        ExtraPropertiesApplier.apply(target, properties);

        assertEquals(42, target.intValue);
        assertEquals(123456789L, target.longValue);
        assertTrue(target.booleanValue);
        assertEquals(3.14, target.doubleValue, 0.001);
        assertEquals("hello", target.stringValue);
    }

    @Test
    public void ignoresEmptyUnknownAndNullEntries() {
        TestTarget target = new TestTarget();
        Map<String, Object> properties = new HashMap<String, Object>();
        properties.put(null, "value");
        properties.put("", "value");
        properties.put("intValue", null);
        properties.put("unknown", "value");

        ExtraPropertiesApplier.apply(target, null);
        ExtraPropertiesApplier.apply(target, new HashMap<String, Object>());
        ExtraPropertiesApplier.apply(target, properties);

        assertEquals(0, target.intValue);
    }

    public static class TestTarget {
        private int intValue;
        private long longValue;
        private boolean booleanValue;
        private double doubleValue;
        private String stringValue;

        public void setIntValue(int value) { this.intValue = value; }
        public void setLongValue(long value) { this.longValue = value; }
        public void setBooleanValue(boolean value) { this.booleanValue = value; }
        public void setDoubleValue(double value) { this.doubleValue = value; }
        public void setStringValue(String value) { this.stringValue = value; }
    }
}
