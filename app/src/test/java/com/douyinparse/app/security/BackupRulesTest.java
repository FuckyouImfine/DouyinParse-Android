package com.douyinparse.app.security;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.content.pm.ApplicationInfo;
import android.content.res.XmlResourceParser;

import androidx.test.core.app.ApplicationProvider;

import com.douyinparse.app.R;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.xmlpull.v1.XmlPullParser;

import java.util.HashSet;
import java.util.Set;

/**
 * 备份与换机迁移安全配置守卫：禁止明文 Cookie/历史/缓存进入系统备份或设备迁移。
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class BackupRulesTest {

    private static final String[] SENSITIVE_DOMAINS = {
            "root", "file", "database", "sharedpref", "external"
    };

    @Test
    public void allowBackupFlagIsDisabled() {
        ApplicationInfo info = ApplicationProvider.getApplicationContext().getApplicationInfo();
        assertEquals("应用不得开启 Android 自动备份", 0, info.flags & ApplicationInfo.FLAG_ALLOW_BACKUP);
    }

    @Test
    public void fullBackupRulesExcludeEverySensitiveDomain() throws Exception {
        Set<String> excludes = readExcludes(R.xml.backup_rules);
        for (String domain : SENSITIVE_DOMAINS) {
            assertTrue("缺少 fullBackupContent 排除: " + domain,
                    excludes.contains(domain + "|."));
        }
    }

    @Test
    public void dataExtractionRulesExcludeCloudBackupAndDeviceTransfer() throws Exception {
        Set<String> excludes = readDataExtractionExcludes(R.xml.data_extraction_rules);
        for (String section : new String[]{"cloud-backup", "device-transfer"}) {
            for (String domain : SENSITIVE_DOMAINS) {
                assertTrue("缺少 " + section + " 排除: " + domain,
                        excludes.contains(section + "|" + domain + "|."));
            }
        }
    }

    private static Set<String> readExcludes(int xmlResId) throws Exception {
        Set<String> result = new HashSet<>();
        XmlResourceParser parser = ApplicationProvider.getApplicationContext()
                .getResources().getXml(xmlResId);
        try {
            int event = parser.getEventType();
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG && "exclude".equals(parser.getName())) {
                    String domain = parser.getAttributeValue(null, "domain");
                    String path = parser.getAttributeValue(null, "path");
                    result.add(domain + "|" + path);
                }
                event = parser.next();
            }
        } finally {
            parser.close();
        }
        return result;
    }

    private static Set<String> readDataExtractionExcludes(int xmlResId) throws Exception {
        Set<String> result = new HashSet<>();
        String section = "";
        XmlResourceParser parser = ApplicationProvider.getApplicationContext()
                .getResources().getXml(xmlResId);
        try {
            int event = parser.getEventType();
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG) {
                    String name = parser.getName();
                    if ("cloud-backup".equals(name) || "device-transfer".equals(name)) {
                        section = name;
                    } else if ("exclude".equals(name)) {
                        String domain = parser.getAttributeValue(null, "domain");
                        String path = parser.getAttributeValue(null, "path");
                        result.add(section + "|" + domain + "|" + path);
                    }
                } else if (event == XmlPullParser.END_TAG
                        && ("cloud-backup".equals(parser.getName())
                        || "device-transfer".equals(parser.getName()))) {
                    section = "";
                }
                event = parser.next();
            }
        } finally {
            parser.close();
        }
        return result;
    }
}