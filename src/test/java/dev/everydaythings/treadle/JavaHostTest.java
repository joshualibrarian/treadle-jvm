package dev.everydaythings.treadle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.everydaythings.treadle.pattern.Pattern;
import dev.everydaythings.treadle.pattern.PatternException;
import dev.everydaythings.treadle.schema.SchemaDefinition;
import dev.everydaythings.treadle.schema.SchemaField;
import dev.everydaythings.treadle.schema.SchemaShape;
import dev.everydaythings.treadle.schema.SchemaType;
import dev.everydaythings.treadle.schema.SchemaVersion;
import dev.everydaythings.treadle.value.FormulaValue;
import dev.everydaythings.treadle.value.InstantValue;
import dev.everydaythings.treadle.value.NumberValue;
import dev.everydaythings.treadle.value.QuantityValue;
import dev.everydaythings.treadle.value.StructValue;
import dev.everydaythings.treadle.value.Value;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A Java host's session with a bundle, through only what README.md documents, called as its Java paragraph says. */
class JavaHostTest {
    private static final Fragment KITCHEN = new Fragment("kitchen", """
        /// A dish as the kitchen writes it.
        #recipe: { @name: "Recipe", name: #text, serves: #int & 1..12, prep: ~duration, cook: ~duration, total: ~duration }
        pancakes: #recipe & { name: "Pancakes", serves: 4, prep: 10min, cook: 15min, total: prep + cook }
        """);

    private static final Fragment APP = new Fragment("app", """
        use pantry
        $site: { host: #string, port: #int & 1..65535 }
        url:   "http://${$site.host}:${$site.port}/"
        ready: $device.now + pancakes.total
        flour: stock.flour
        """);

    private static final Fragment PANTRY = new Fragment("pantry", "stock: { flour: 2kg }");

    private static Evaluation loadBundle() throws IOException, InterruptedException {
        LoadOptions options = new LoadOptions()
            .withBudgets(Budgets.DEFAULT.withSteps(100_000))
            .withConstants(Map.of("site", Map.of("host", "localhost", "port", 8080)))
            .withImports(name -> name.equals("pantry") ? List.of(PANTRY) : null)
            .withBundleName("app");
        return Treadle.load(List.of(APP, KITCHEN), options);
    }

    private static Value fieldOf(Value container, String name) {
        return assertInstanceOf(StructValue.class, container).getFields().get(name).getValue();
    }

    @Test
    void aJavaHostLoadsABundleWithOptionsAndReadsItsValues() throws IOException, InterruptedException {
        Evaluation evaluation = loadBundle();
        assertEquals(List.of(), evaluation.verify());

        Value pancakes = fieldOf(evaluation.getRoot(), "pancakes");
        NumberValue serves = assertInstanceOf(NumberValue.class, fieldOf(pancakes, "serves"));
        assertEquals(BigInteger.valueOf(4), serves.getExact().getNumerator());
        QuantityValue total = assertInstanceOf(QuantityValue.class, fieldOf(pancakes, "total"));
        assertEquals("min", total.getUnit());
        assertEquals(BigInteger.valueOf(1_500_000), evaluation.inBaseUnits(total).getExact().getNumerator());

        Map<String, Object> data = evaluation.toHost();
        assertEquals("http://localhost:8080/", data.get("url"));
        assertEquals(Map.of("value", 2L, "unit", "kg"), data.get("flour"));
        assertEquals(Map.of("value", 25L, "unit", "min"), ((Map<?, ?>) data.get("pancakes")).get("total"));
    }

    @Test
    void aJavaHostRunsAFormulaWithItsAnswersAndExportsWhatTheRunGives() throws IOException, InterruptedException {
        Evaluation evaluation = loadBundle();
        assertEquals(List.of(List.of("ready")), evaluation.formulas().stream().map(FormulaAt::getPath).toList());
        FormulaValue ready = assertInstanceOf(FormulaValue.class, fieldOf(evaluation.getRoot(), "ready"));

        Run run = new Run(evaluation, Map.of("device", Map.of("now", Instant.ofEpochMilli(0))));
        RunResult result = run.evaluate(ready);
        assertEquals(List.of(), result.getErrors());
        assertEquals(25 * 60_000L, assertInstanceOf(InstantValue.class, result.getValue()).getEpochMillis());
        assertEquals(List.of(), run.getErrors());

        ExportOptions export = new ExportOptions()
            .withFormula(formula -> {
                ExportOptions asInstants = new ExportOptions().withInstant(Instant::ofEpochMilli);
                return Treadle.toHost(run.evaluate(formula).getValue(), asInstants);
            })
            .withQuantity((quantity, powers) -> quantity.getNumber() + " " + powers);
        Map<String, Object> data = evaluation.toHost(export);
        assertEquals(Instant.ofEpochMilli(25 * 60_000L), data.get("ready"));
        assertEquals("2 {kg=1}", data.get("flour"));
        assertInstanceOf(InstantValue.class, Treadle.instant(0));
        assertInstanceOf(QuantityValue.class, evaluation.quantity(90L, "km/h"));
    }

    @Test
    void aJavaHostAnswersAFunctionItsContractDeclares() throws IOException, InterruptedException {
        Fragment exchange = new Fragment("exchange", """
            $fx: { rate(from, to): #number }
            total: 40 * $fx.rate("EUR", "USD")
            """);
        HostFunction rate = arguments -> arguments.equals(List.of("EUR", "USD")) ? 2 : 0;
        Evaluation evaluation = Treadle.load(List.of(exchange), new LoadOptions().withConstants(Map.of("fx", Map.of("rate", rate))));
        assertEquals(List.of(), evaluation.verify());
        assertEquals(80L, evaluation.toHost().get("total"));

        HostFunction down = arguments -> {
            throw new IllegalStateException("no rate today");
        };
        Evaluation failed = Treadle.load(List.of(exchange), new LoadOptions().withConstants(Map.of("fx", Map.of("rate", down))));
        List<String> messages = failed.verify().stream().map(TreadleError::getMessage).toList();
        assertEquals(List.of("$fx.rate: the host could not answer — no rate today"), messages);
        assertEquals(ErrorCode.HOST_FAILURE, failed.verify().get(0).getCode());
    }

    @Test
    void aJavaHostReflectsTheBundlesDefinitionsContractsAndAxes() throws IOException, InterruptedException {
        Evaluation evaluation = loadBundle();
        SchemaDefinition definition = Treadle.describeDefinitions(evaluation).get("#recipe");
        assertEquals(List.of("A dish as the kitchen writes it."), definition.getDocs());
        SchemaShape recipe = switch (definition.getType()) {
            case SchemaType.Struct struct -> struct.getShape();
            default -> throw new AssertionError("#recipe is a struct, not " + definition.getType());
        };
        assertEquals(List.of("name", "serves", "prep", "cook", "total"), recipe.getFields().stream().map(SchemaField::getName).toList());
        assertTrue(recipe.getFields().stream().allMatch(SchemaField::isRequired));
        assertTrue(recipe.isClosed());

        assertTrue(Treadle.describeContracts(evaluation).containsKey("site"));
        assertTrue(Treadle.describeAxes(evaluation).stream().anyMatch(axis -> axis.getName().equals("duration")));
        StructValue annotations = Treadle.annotationsOf(evaluation, "#recipe");
        assertNotNull(annotations);
        assertEquals("Recipe", Treadle.toHost(annotations.getFields().get("name").getValue()));
        assertEquals(List.of("#recipe"), Treadle.provenanceOf(fieldOf(evaluation.getRoot(), "pancakes")));
    }

    @Test
    void aJavaHostReadsEachErrorsCodeAndPlace() throws IOException, InterruptedException {
        Evaluation evaluation = Treadle.load(List.of(KITCHEN, new Fragment("order", "pancakes: { serves: 40 }\nnote: 1 + \"x\"")));
        List<TreadleError> errors = evaluation.verify();
        assertEquals(List.of(ErrorCode.CONFLICT, ErrorCode.TYPE_MISMATCH), errors.stream().map(TreadleError::getCode).toList());

        TreadleError conflict = errors.get(0);
        String kind = switch (conflict.getCode()) {
            case CONFLICT -> "two fragments disagree";
            case FIELD_NOT_ALLOWED -> "misspelt";
            default -> "something else";
        };
        assertEquals("two fragments disagree", kind);
        assertEquals("conflict", conflict.getCode().getText());
        assertEquals(ErrorCode.CONFLICT, ErrorCode.fromText("conflict"));
        assertEquals("order", conflict.getSpan().getFragment().getName(), "said at the later fragment");
        assertEquals(1, conflict.getSpan().getLine());
        assertEquals("conflict: order:1:" + conflict.getSpan().getColumn() + ": " + conflict.getMessage(), conflict.format());
        assertTrue(conflict.render().startsWith("error[conflict]: "), conflict.render());
    }

    @Test
    void aJavaHostReadsABudgetsExhaustion() throws IOException, InterruptedException {
        LoadOptions shortStrings = new LoadOptions().withBudgets(Budgets.DEFAULT.withStringLength(5));
        Evaluation evaluation = Treadle.load(List.of(new Fragment("long", "a: \"xxxx\"\nb: a + a")), shortStrings);
        TreadleError exhausted = evaluation.verify().stream().filter(error -> error.getCode().isBudget()).findFirst().orElseThrow();
        assertEquals(ErrorCode.BUDGET_STRING_LENGTH, exhausted.getCode());
        assertEquals("budget-string-length: " + exhausted.getMessage(), exhausted.format(), "an exhaustion has no place");
    }

    @Test
    void aJavaHostChecksABundlesSchema() throws IOException, InterruptedException {
        Evaluation evaluation = Treadle.load(List.of(new Fragment("data", "@schema: { id: \"recipes\", version: 2 }\nx: 1")));
        assertEquals(List.of(), Treadle.checkSchema(evaluation, new SchemaVersion("recipes", 2)));
        List<TreadleError> mismatched = Treadle.checkSchema(evaluation, new SchemaVersion("recipes", 3));
        assertEquals(List.of(ErrorCode.SCHEMA_MISMATCH), mismatched.stream().map(TreadleError::getCode).toList());
    }

    @Test
    void aJavaHostReadsABundleFromADirectory(@TempDir Path kitchen) throws IOException, InterruptedException {
        Files.writeString(kitchen.resolve("recipe.treadle"), "#recipe: { name: #text }");
        Files.createDirectories(kitchen.resolve("locale"));
        Files.writeString(kitchen.resolve("locale/es.treadle"), "pancakes: #recipe & { name: \"Tortitas\" }");
        List<Fragment> fragments = Treadle.readBundle(kitchen);
        assertEquals(List.of("locale/es", "recipe"), fragments.stream().map(Fragment::getName).toList());
        assertEquals(List.of(), Treadle.load(fragments).verify());
    }

    @Test
    void aJavaHostCompilesAPatternAndCatchesItsRefusal() {
        assertTrue(Pattern.compile("[a-z]+").matches("treadle"));
        PatternException refused = assertThrows(PatternException.class, () -> Pattern.compile("(a?)*"));
        assertEquals(ErrorCode.PATTERN_REFUSED, refused.getCode());
        PatternException exhausted = assertThrows(PatternException.class, () -> Pattern.compile("[a-z]+").matches("a".repeat(200_000)));
        assertEquals(ErrorCode.BUDGET_PATTERN_STEPS, exhausted.getCode());
    }

    @Test
    void aJavaHostCatchesWhatItsResolverAndItsCancellationThrow() throws IOException, InterruptedException {
        LoadOptions locked = new LoadOptions().withImports(name -> {
            throw new IOException("the shelf is locked");
        });
        try {
            Treadle.load(List.of(new Fragment("app", "use pantry")), locked);
            throw new AssertionError("the resolver's IOException reaches the caller");
        } catch (IOException thrown) {
            assertEquals("the shelf is locked", thrown.getMessage());
        }
        LoadOptions cancelled = new LoadOptions().withCancellation(() -> {
            throw new InterruptedException("typing goes on");
        });
        try {
            Treadle.load(List.of(new Fragment("app", "x: { for i in 0..5000 { (\"k${i}\"): i } }")), cancelled);
            throw new AssertionError("the cancellation's InterruptedException reaches the caller");
        } catch (InterruptedException thrown) {
            assertEquals("typing goes on", thrown.getMessage());
        }
    }

    @Test
    void aJavaHostHandsOverAnArrayOfAnyKindAsAList() {
        assertEquals(List.of(1L, 2L, 3L), Treadle.toHost(Treadle.fromHost(new int[] {1, 2, 3})));
        assertEquals(List.of(1.5, 2.5), Treadle.toHost(Treadle.fromHost(new double[] {1.5, 2.5})));
        assertEquals(List.of(true, false), Treadle.toHost(Treadle.fromHost(new boolean[] {true, false})));
        assertEquals(List.of("a", "b"), Treadle.toHost(Treadle.fromHost(new String[] {"a", "b"})));
    }

    @Test
    void aJavaHostHandsOverDataAndReadsTextForItsReader() throws IOException, InterruptedException {
        Value number = Treadle.fromHost(42);
        assertEquals(42L, Treadle.toHost(number));
        Evaluation evaluation =
            Treadle.load(List.of(new Fragment("locale/en-GB", "title: \"Colour\""), new Fragment("locale/en", "title: \"Color\"")));
        Value title = fieldOf(evaluation.getRoot(), "title");
        assertEquals("Colour", Treadle.resolveText(title, "en-GB"));
        assertEquals("Color", Treadle.resolveText(title, "en-US"));
        assertEquals("kitchen", Treadle.fragmentName("kitchen.treadle"));
        assertTrue(Treadle.isFragment("kitchen.treadle"));
        List<Fragment> ordered = Treadle.orderFragments(List.of(new Fragment("b", ""), new Fragment("a", "")));
        assertEquals(List.of("a", "b"), ordered.stream().map(Fragment::getName).toList());
        assertEquals(4, Treadle.STANDARD_LIBRARY.size());
        assertTrue(Treadle.VERSION.startsWith(Treadle.LANGUAGE_VERSION + "."));
    }
}
