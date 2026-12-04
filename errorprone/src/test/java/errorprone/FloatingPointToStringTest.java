package errorprone;

import com.google.errorprone.CompilationTestHelper;
import org.junit.Test;

public class FloatingPointToStringTest {

  private final CompilationTestHelper compilationHelper =
      CompilationTestHelper.newInstance(FloatingPointToString.class, getClass());

  @Test
  public void rejectsExplicitConversions() {
    compilationHelper
        .addSourceLines(
            "Test.java",
            "import java.math.BigDecimal;",
            "import java.text.NumberFormat;",
            "import java.util.Formatter;",
            "import java.util.Objects;",
            "class Test {",
            "  void explicit(double d, float f, Double boxed,",
            "      StringBuilder sb, StringBuffer buf) {",
            "    // BUG: Diagnostic contains: Do not convert a float/double to decimal text",
            "    BigDecimal.valueOf(d);",
            "    // BUG: Diagnostic contains: Do not convert a float/double to decimal text",
            "    BigDecimal.valueOf(f);",
            "    // BUG: Diagnostic contains: Do not convert a float/double to decimal text",
            "    Double.toString(d);",
            "    // BUG: Diagnostic contains: Do not convert a float/double to decimal text",
            "    Float.toString(f);",
            "    // BUG: Diagnostic contains: Do not convert a float/double to decimal text",
            "    boxed.toString();",
            "    // BUG: Diagnostic contains: Do not convert a float/double to decimal text",
            "    String.valueOf(d);",
            "    // BUG: Diagnostic contains: Do not convert a float/double to decimal text",
            "    String.valueOf(boxed);",
            "    // BUG: Diagnostic contains: Do not convert a float/double to decimal text",
            "    Objects.toString(boxed);",
            "    // BUG: Diagnostic contains: Do not convert a float/double to decimal text",
            "    sb.append(d);",
            "    // BUG: Diagnostic contains: Do not convert a float/double to decimal text",
            "    sb.insert(0, f);",
            "    // BUG: Diagnostic contains: Do not convert a float/double to decimal text",
            "    buf.append(boxed);",
            "    // BUG: Diagnostic contains: Do not convert a float/double to decimal text",
            "    String.format(\"%.2f\", d);",
            "    // BUG: Diagnostic contains: Do not convert a float/double to decimal text",
            "    \"%s\".formatted(boxed);",
            "    // BUG: Diagnostic contains: Do not convert a float/double to decimal text",
            "    new Formatter().format(\"%e\", d);",
            "    // BUG: Diagnostic contains: Do not convert a float/double to decimal text",
            "    NumberFormat.getInstance().format(d);",
            "  }",
            "}")
        .doTest();
  }

  @Test
  public void rejectsStringConcatenation() {
    compilationHelper
        .addSourceLines(
            "Test.java",
            "import org.slf4j.Logger;",
            "import org.slf4j.LoggerFactory;",
            "class Test {",
            "  private final Logger logger = LoggerFactory.getLogger(Test.class);",
            "  String concat(double d, Double boxed, String s) {",
            "    // BUG: Diagnostic contains: Do not convert a float/double to decimal text",
            "    String a = \"ratio=\" + d;",
            "    // BUG: Diagnostic contains: Do not convert a float/double to decimal text",
            "    String b = boxed + s;",
            "    // BUG: Diagnostic contains: Do not convert a float/double to decimal text",
            "    s += d;",
            "    logger.info(a);",
            "    // BUG: Diagnostic contains: Do not convert a float/double to decimal text",
            "    throw new IllegalStateException(\"bad \" + d);",
            "  }",
            "}")
        .doTest();
  }

  @Test
  public void rejectsMethodReferences() {
    compilationHelper
        .addSourceLines(
            "Test.java",
            "import java.math.BigDecimal;",
            "import java.util.function.DoubleFunction;",
            "import java.util.function.Function;",
            "class Test {",
            "  void references() {",
            "    // BUG: Diagnostic contains: Do not convert a float/double to decimal text",
            "    DoubleFunction<BigDecimal> a = BigDecimal::valueOf;",
            "    // BUG: Diagnostic contains: Do not convert a float/double to decimal text",
            "    DoubleFunction<String> b = String::valueOf;",
            "    // BUG: Diagnostic contains: Do not convert a float/double to decimal text",
            "    Function<Double, String> c = String::valueOf;",
            "    // BUG: Diagnostic contains: Do not convert a float/double to decimal text",
            "    Function<Double, String> d = Object::toString;",
            "    // BUG: Diagnostic contains: Do not convert a float/double to decimal text",
            "    DoubleFunction<String> e = Double::toString;",
            "  }",
            "}")
        .doTest();
  }

  @Test
  public void allowsNonFloatingAndLoggerOnlyUses() {
    compilationHelper
        .addSourceLines(
            "Test.java",
            "import java.math.BigDecimal;",
            "import java.util.function.Function;",
            "import java.util.function.LongFunction;",
            "import org.slf4j.Logger;",
            "import org.slf4j.LoggerFactory;",
            "class Test {",
            "  private static final double RATE = 1.5;",
            "  private final Logger logger = LoggerFactory.getLogger(Test.class);",
            "  void safe(double d, long l, int i, StringBuilder sb) {",
            "    BigDecimal.valueOf(l);",
            "    BigDecimal.valueOf(i);",
            "    BigDecimal.valueOf(l, 2);",
            "    new BigDecimal(\"0.0001\").toString();",
            "    String.valueOf(l);",
            "    String.format(\"%d\", l);",
            "    sb.append(i).append(\"x\");",
            "    String a = \"count=\" + l;",
            "    String b = \"rate=\" + RATE + 2.5;",
            "    Double.toHexString(d);",
            "    Double.compare(d, 1.0);",
            "    Long.toString(l);",
            "    logger.debug(\"ratio: \" + d);",
            "    logger.info(\"{} {}\", String.valueOf(d), (\"x\" + d));",
            "    logger.warn(\"a\" + (d + \"b\"), BigDecimal.valueOf(d));",
            "    Function<Integer, String> f = String::valueOf;",
            "    LongFunction<BigDecimal> g = BigDecimal::valueOf;",
            "  }",
            "}")
        .doTest();
  }
}
