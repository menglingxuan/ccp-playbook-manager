package ac.core.service.batch;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** Scoped search of the batch console: name/file/sheet/desc, plain text, negation and quotes. */
class BatchQueryTest {

    private static BatchQuery.Row row(String name, String file, String sheet, String note,
            String tags, String product, String id) {
        return new BatchQuery.Row() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public String sourceFilename() {
                return file;
            }

            @Override
            public String sheetName() {
                return sheet;
            }

            @Override
            public String note() {
                return note;
            }

            @Override
            public String tags() {
                return tags;
            }

            @Override
            public String productName() {
                return product;
            }

            @Override
            public String id() {
                return id;
            }
        };
    }

    private static BatchQuery.Row sample() {
        return row("Untitled 2", "irs_2026-03.csv", "Sheet1", "月度对账", ",tag1,tag2,", "IRS Simple",
                "8f14e45f-ceea-467a-9a1f-2b2b2b2b2b2b");
    }

    @Test
    void scopesLookAtOnePartOfTheBatch() {
        BatchQuery name = BatchQuery.parse("name:untitled");
        assertThat(name.advanced()).isTrue();
        assertThat(name.matches(sample())).isTrue();
        assertThat(BatchQuery.parse("name:other").matches(sample())).isFalse();

        assertThat(BatchQuery.parse("file:2026-03").matches(sample())).isTrue();
        // the sheet scope never reaches the file name
        assertThat(BatchQuery.parse("sheet:sheet1").matches(sample())).isTrue();
        assertThat(BatchQuery.parse("sheet:2026").matches(sample())).isFalse();
        assertThat(BatchQuery.parse("desc:月度").matches(sample())).isTrue();
        assertThat(BatchQuery.parse("desc:march").matches(sample())).isFalse();
    }

    @Test
    void bareTextSearchesEveryColumn() {
        BatchQuery query = BatchQuery.parse("tag2");
        assertThat(query.advanced()).isFalse();
        assertThat(query.matches(sample())).isTrue();
        assertThat(BatchQuery.parse("2026-03").matches(sample())).isTrue();
        // two words are two conditions, which the plain SQL LIKE cannot express
        assertThat(BatchQuery.parse("irs simple").advanced()).isTrue();
        assertThat(BatchQuery.parse("irs simple").matches(sample())).isTrue();
    }

    @Test
    void severalConditionsAreCombinedWithAnd() {
        assertThat(BatchQuery.parse("name:Untitled file:irs").matches(sample())).isTrue();
        assertThat(BatchQuery.parse("name:Untitled file:ois").matches(sample())).isFalse();
        // the quoted form keeps a value with spaces in one token
        assertThat(BatchQuery.parse("name:\"Untitled 2\"").matches(sample())).isTrue();
    }

    @Test
    void negationCoversScopesAndBareText() {
        assertThat(BatchQuery.parse("!sheet:Sheet2").matches(sample())).isTrue();
        assertThat(BatchQuery.parse("!sheet:Sheet1").matches(sample())).isFalse();
        assertThat(BatchQuery.parse("not:desc:月度").matches(sample())).isFalse();
        assertThat(BatchQuery.parse("name:Untitled !file:2026").matches(sample())).isFalse();
        // a negated box only expression still needs the row source
        assertThat(BatchQuery.parse("!tag9").advanced()).isTrue();
    }

    @Test
    void operatorLookingValuesAreSearchedAsWritten() {
        // there is no operator language in the batch box: "contains:" is just text
        assertThat(BatchQuery.parse("name:contains:").matches(sample())).isFalse();
        assertThat(BatchQuery.parse("desc:contains:月度").matches(sample())).isFalse();
        assertThat(BatchQuery.parse("name:eq").matches(sample())).isFalse();
    }

    @Test
    void emptyQueryKeepsTheSqlPath() {
        assertThat(BatchQuery.parse(null).isEmpty()).isTrue();
        assertThat(BatchQuery.parse("   ").isEmpty()).isTrue();
        assertThat(BatchQuery.parse("   ").advanced()).isFalse();
        // a scope without a value carries no condition
        assertThat(BatchQuery.parse("name:").isEmpty()).isTrue();
    }

    @Test
    void tokenizerSplitsBlanksAndKeepsQuotedRuns() {
        assertThat(BatchQuery.tokenize("name:\"Untitled 2\" file:irs"))
                .containsExactly("name:Untitled 2", "file:irs");
        assertThat(BatchQuery.tokenize("  ")).isEmpty();
    }
}
