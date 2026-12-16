package us.bringardner.parley.core.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import us.bringardner.parley.core.setting.Records;
import us.bringardner.parley.core.setting.SettingDescriptor;
import us.bringardner.parley.core.setting.SettingType;

/** A setting that is a list of records, such as the servers a server may link to */
public class TestRecordsSetting {

	private static SettingDescriptor links() {
		return SettingDescriptor.builder("links", SettingType.RECORDS)
				.label("Links")
				.fields(
						SettingDescriptor.builder("name", SettingType.TEXT).label("Name").required(true).build(),
						SettingDescriptor.builder("host", SettingType.TEXT).label("Host").required(true).build(),
						SettingDescriptor.builder("port", SettingType.WHOLE_NUMBER).min(0).max(65535).build(),
						SettingDescriptor.builder("secure", SettingType.TRUE_FALSE).defaultValue("false").build(),
						SettingDescriptor.builder("mode", SettingType.CHOICE).allowed("fast", "slow").build())
				.build();
	}

	private static Map<String, String> record(String... kv) {
		Map<String, String> m = new LinkedHashMap<>();
		for (int i = 0; i < kv.length; i += 2) {
			m.put(kv[i], kv[i + 1]);
		}
		return m;
	}

	@Test
	public void theDescriptorHasTheFieldsOfOneRecord() {
		SettingDescriptor d = links();
		assertEquals(5, d.getFields().size());
		assertEquals("name", d.getFields().get(0).getKey());
		assertEquals(SettingType.WHOLE_NUMBER, d.getFields().get(2).getType());
		assertTrue(SettingDescriptor.builder("port", SettingType.WHOLE_NUMBER).build().getFields().isEmpty());
	}

	@Test
	public void aListOfRecordsNeedsFieldsAndCanNotNestAnother() {
		assertThrows(IllegalArgumentException.class, () -> SettingDescriptor.builder("x", SettingType.RECORDS).build());
		assertThrows(IllegalArgumentException.class, () -> SettingDescriptor.builder("x", SettingType.RECORDS).fields(links()).build());
	}

	@Test
	public void recordsAreReadAndWrittenInOrder() {
		List<Map<String, String>> records = Records.parse("name=a,host=x,port=1; name=b ,host=y");
		assertEquals(2, records.size());
		assertEquals("a", records.get(0).get("name"));
		assertEquals("b", records.get(1).get("name"));
		assertEquals("name=a,host=x,port=1;name=b,host=y", Records.format(records));
		assertEquals(records, Records.parse(Records.format(records)));
		assertEquals("name=a", Records.format(List.of(record("name", "a", "host", " "))), "an empty field is left out");
		assertEquals("", Records.format(List.of()));
		assertTrue(Records.parse(null).isEmpty());
		assertTrue(Records.parse("  ").isEmpty());
		assertTrue(Records.parse("name=a;;name=b").size() == 2, "an empty record is skipped");
	}

	@Test
	public void aValueThatCanNotBeWrittenIsRefused() {
		assertThrows(IllegalArgumentException.class, () -> Records.format(List.of(record("name", "a,b"))));
		assertThrows(IllegalArgumentException.class, () -> Records.format(List.of(record("name", "a;b"))));
		assertThrows(IllegalArgumentException.class, () -> Records.format(List.of(record("name", "a\nb"))));
		assertThrows(IllegalArgumentException.class, () -> Records.format(List.of(record("na=me", "a"))));
	}

	@Test
	public void aBadFormIsRefusedWhenItIsRead() {
		assertThrows(IllegalArgumentException.class, () -> Records.parse("name=a,oops"));
		assertThrows(IllegalArgumentException.class, () -> Records.parse("name=a,name=b"));
		assertThrows(IllegalArgumentException.class, () -> Records.parse("=a"));
	}

	@Test
	public void everyRecordIsChecked() {
		SettingDescriptor d = links();
		assertNull(d.check(null));
		assertNull(d.check(""));
		assertNull(d.check("name=a,host=x"));
		assertNull(d.check("name=a,host=x,port=6697,secure=true,mode=fast;name=B,host=y"));
		assertTrue(d.check("name=a,host=x;name=A,host=y").contains("used twice"), "names are unique, in any case");
		assertTrue(d.check("name=a").contains("host is needed"));
		assertTrue(d.check("host=x").contains("name is needed"));
		assertTrue(d.check("name=a,host=x,colour=red").contains("colour"));
		assertTrue(d.check("name=a,host=x,port=abc").contains("port"));
		assertTrue(d.check("name=a,host=x,port=70000").contains("port"));
		assertTrue(d.check("name=a,host=x,secure=maybe").contains("secure"));
		assertTrue(d.check("name=a,host=x,mode=medium").contains("mode"));
		assertTrue(d.check("name=a,host=x;name=b,host=y,port=zzz").contains("record 2 (b)"), "it says which record");
		assertTrue(d.check("name=a,oops").contains("not name=value"));
	}

	@Test
	public void aValueWithNoEqualsIsAnOlderFormForTheObjectToCheck() {
		SettingDescriptor d = links();
		assertFalse(Records.isRecords("a,b"));
		assertNull(d.check("a,b"));
		assertTrue(Records.isRecords("name=a"));
	}
}
