package com.zhipinyuntu.talent.inventory.core;

import com.zhipinyuntu.talent.inventory.core.model.RawRowRecord;
import com.zhipinyuntu.talent.inventory.core.parser.InventoryParseException;
import com.zhipinyuntu.talent.inventory.core.parser.InventoryParser;
import com.zhipinyuntu.talent.inventory.core.parser.ParsedWorkbook;
import com.zhipinyuntu.talent.inventory.core.parser.SampleWorkbookFactory;
import org.junit.jupiter.api.Test;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class InventoryParserTest {

    private final InventoryParser parser = new InventoryParser();
    private final SampleWorkbookFactory factory = new SampleWorkbookFactory();

    @Test
    void normalSampleRoundTripProduces120Employees() {
        byte[] xlsx = factory.buildSampleXlsx("NORMAL_SEED");
        assertThat(xlsx).isNotEmpty();
        ParsedWorkbook pw = parser.parse("normal.xlsx", xlsx);
        assertThat(pw.rows()).hasSize(120 + 8 + 12 + 30 + 1);
        List<RawRowRecord> emp = pw.rows().stream().filter(r -> "EMPLOYEE".equals(r.entityType())).toList();
        assertThat(emp).hasSize(120);
        assertThat(emp.get(0).rowIndex()).isEqualTo(2);
        assertThat(emp.get(0).rawMap()).containsEntry("employee_no", "GJ0001");
        assertThat(emp.get(0).rawMap().get("reported_headcount")).isNull();
        assertThat(pw.fileHash()).hasSize(64);
    }

    @Test
    void allThreeSamplesAreValidXlsxAndDownloadTemplateWorks() {
        for (String code : factory.sampleCodes()) {
            ParsedWorkbook pw = parser.parse(code + ".xlsx", factory.buildSampleXlsx(code));
            assertThat(pw.rowCounts().get("EMPLOYEE")).isEqualTo(120);
        }
        assertThat(factory.buildTemplateXlsx()).isNotEmpty();
        assertThat(factory.buildTemplateCsvZip()).isNotEmpty();
    }

    @Test
    void csvQuotedCommaAndSensitiveColumnsIgnored() {
        String csv = "工号,姓名,部门编码,岗位编码,绩效等级,潜力等级,成果与职责说明,身份证号,手机号\n"
                + "GJ0001,张三,IB,IB-EXEC,A,高,\"负责A,B两个模块\",110101199001011234,13812345678\n";
        byte[] data = csv.getBytes(StandardCharsets.UTF_8);
        ParsedWorkbook pw = parser.parse("test.csv", data);
        assertThat(pw.rows()).hasSize(1);
        RawRowRecord r = pw.rows().get(0);
        assertThat(r.parsedMap().get("potential_level")).isEqualTo("HIGH");
        assertThat(r.rawMap().values()).noneMatch(v -> v.contains("1101011990") || v.contains("13812345678"));
        assertThat(r.parsedMap().values()).noneMatch(v -> String.valueOf(v).contains("1101011990"));
        assertThat(pw.ignoredSensitiveColumns()).containsExactlyInAnyOrder("身份证号", "手机号");
        assertThat(pw.ignoredSensitiveCellCount()).isEqualTo(2);
        assertThat(String.valueOf(r.parsedMap().get("outcome_summary"))).contains("A,B");
    }

    @Test
    void gb18030CsvFallbackWorks() {
        String csv = "工号,姓名,部门编码,岗位编码,绩效等级,潜力等级\nGJ0002,李四,RS,RS-ANALYST,B,中\n";
        ParsedWorkbook pw = parser.parse("gbk.csv", csv.getBytes(Charset.forName("GB18030")));
        assertThat(pw.encoding()).isEqualTo("GB18030");
        assertThat(pw.rows()).hasSize(1);
        assertThat(pw.rows().get(0).parsedMap().get("display_name")).isEqualTo("李四");
    }

    @Test
    void invalidFileTypeAndEmptyFileThrowRegisteredCodes() {
        assertThatThrownBy(() -> parser.parse("a.txt", "hello".getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(InventoryParseException.class)
                .extracting(e -> ((InventoryParseException) e).code()).isEqualTo(60001);
        assertThatThrownBy(() -> parser.parse("a.xlsx", new byte[0]))
                .isInstanceOf(InventoryParseException.class)
                .extracting(e -> ((InventoryParseException) e).code()).isEqualTo(45005);
        byte[] big = new byte[(int) (10 * 1024 * 1024 + 10)];
        assertThatThrownBy(() -> parser.parse("big.xlsx", big))
                .isInstanceOf(InventoryParseException.class)
                .extracting(e -> ((InventoryParseException) e).code()).isEqualTo(60005);
    }
}
