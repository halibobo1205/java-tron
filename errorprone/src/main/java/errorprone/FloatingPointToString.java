package errorprone;

import com.google.auto.service.AutoService;
import com.google.errorprone.BugPattern;
import com.google.errorprone.VisitorState;
import com.google.errorprone.bugpatterns.BugChecker;
import com.google.errorprone.matchers.Description;
import com.google.errorprone.util.ASTHelpers;
import com.sun.source.tree.BinaryTree;
import com.sun.source.tree.CompoundAssignmentTree;
import com.sun.source.tree.MemberReferenceTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.ParenthesizedTree;
import com.sun.source.tree.Tree;
import com.sun.source.util.TreePath;
import com.sun.tools.javac.code.Symbol;
import com.sun.tools.javac.code.Type;
import java.util.Collections;
import java.util.List;
import javax.lang.model.type.TypeKind;

/**
 * Forbids rendering a {@code float} / {@code double} as decimal text.
 *
 * <p>{@code Double.toString} and {@code Float.toString} switched algorithms in JDK 19
 * (JDK-4511638), so the same value can produce different digits on different JDKs. Anything
 * built on that text, such as {@code BigDecimal.valueOf(double)}, string concatenation,
 * {@code StringBuilder.append(double)} or {@code String.format}, can then diverge between nodes.
 * Expressions that only feed an SLF4J logger, and compile-time constants, are not reported.
 */
@AutoService(BugChecker.class)
@BugPattern(
    name = "FloatingPointToString",
    summary = "Do not convert a float/double to decimal text: Double.toString and Float.toString "
        + "changed in JDK 19, so the digits are not stable across JDK versions.",
    severity = BugPattern.SeverityLevel.ERROR
)
public class FloatingPointToString extends BugChecker
    implements BugChecker.MethodInvocationTreeMatcher, BugChecker.MemberReferenceTreeMatcher,
    BugChecker.BinaryTreeMatcher, BugChecker.CompoundAssignmentTreeMatcher {

  @Override
  public Description matchMethodInvocation(MethodInvocationTree tree, VisitorState state) {
    Symbol symbol = ASTHelpers.getSymbol(tree);
    if (!(symbol instanceof Symbol.MethodSymbol)) {
      return Description.NO_MATCH;
    }
    Symbol.MethodSymbol method = (Symbol.MethodSymbol) symbol;
    boolean floatingInput = isFloatingToString(method)
        || tree.getArguments().stream().anyMatch(arg -> isFloating(ASTHelpers.getType(arg), state));
    if (!floatingInput || !rendersDecimalText(method, state) || feedsLoggerOnly(state)) {
      return Description.NO_MATCH;
    }
    return describeMatch(tree);
  }

  @Override
  public Description matchMemberReference(MemberReferenceTree tree, VisitorState state) {
    Symbol symbol = ASTHelpers.getSymbol(tree);
    if (!(symbol instanceof Symbol.MethodSymbol)) {
      return Description.NO_MATCH;
    }
    Symbol.MethodSymbol method = (Symbol.MethodSymbol) symbol;
    if (!rendersDecimalText(method, state)) {
      return Description.NO_MATCH;
    }
    boolean floatingInput = isFloatingToString(method)
        || method.getParameters().stream().anyMatch(param -> isFloating(param.type, state))
        || descriptorParameters(tree, state).stream().anyMatch(type -> isFloating(type, state));
    return floatingInput ? describeMatch(tree) : Description.NO_MATCH;
  }

  @Override
  public Description matchBinary(BinaryTree tree, VisitorState state) {
    if (tree.getKind() != Tree.Kind.PLUS
        || !isString(ASTHelpers.getType(tree), state)
        || ASTHelpers.constValue(tree) != null) {
      return Description.NO_MATCH;
    }
    if (!isFloating(ASTHelpers.getType(tree.getLeftOperand()), state)
        && !isFloating(ASTHelpers.getType(tree.getRightOperand()), state)) {
      return Description.NO_MATCH;
    }
    return feedsLoggerOnly(state) ? Description.NO_MATCH : describeMatch(tree);
  }

  @Override
  public Description matchCompoundAssignment(CompoundAssignmentTree tree, VisitorState state) {
    if (tree.getKind() != Tree.Kind.PLUS_ASSIGNMENT
        || !isString(ASTHelpers.getType(tree.getVariable()), state)
        || !isFloating(ASTHelpers.getType(tree.getExpression()), state)) {
      return Description.NO_MATCH;
    }
    return describeMatch(tree);
  }

  private static boolean rendersDecimalText(Symbol.MethodSymbol method, VisitorState state) {
    String name = method.getSimpleName().toString();
    if (name.equals("toString") && method.getParameters().isEmpty()) {
      return true;
    }
    switch (method.owner.getQualifiedName().toString()) {
      case "java.lang.Double":
      case "java.lang.Float":
      case "java.util.Objects":
        return name.equals("toString");
      case "java.math.BigDecimal":
        return name.equals("valueOf");
      case "java.lang.String":
        return name.equals("valueOf") || name.equals("format") || name.equals("formatted");
      case "java.lang.StringBuilder":
      case "java.lang.StringBuffer":
        return name.equals("append") || name.equals("insert");
      case "java.util.Formatter":
        return name.equals("format");
      default:
        Type format = state.getTypeFromString("java.text.Format");
        return name.equals("format") && format != null
            && ASTHelpers.isSubtype(method.owner.type, format, state);
    }
  }

  private static boolean isFloatingToString(Symbol.MethodSymbol method) {
    String owner = method.owner.getQualifiedName().toString();
    return (owner.equals("java.lang.Double") || owner.equals("java.lang.Float"))
        && method.getSimpleName().contentEquals("toString");
  }

  private static List<Type> descriptorParameters(MemberReferenceTree tree, VisitorState state) {
    Type type = ASTHelpers.getType(tree);
    Type descriptor = type == null ? null : state.getTypes().findDescriptorType(type);
    return descriptor == null ? Collections.emptyList() : descriptor.getParameterTypes();
  }

  private static boolean isFloating(Type type, VisitorState state) {
    if (type == null) {
      return false;
    }
    TypeKind kind = state.getTypes().unboxedTypeOrType(type).getKind();
    return kind == TypeKind.DOUBLE || kind == TypeKind.FLOAT;
  }

  private static boolean isString(Type type, VisitorState state) {
    return type != null && ASTHelpers.isSameType(type, state.getSymtab().stringType, state);
  }

  private static boolean feedsLoggerOnly(VisitorState state) {
    Type logger = state.getTypeFromString("org.slf4j.Logger");
    if (logger == null) {
      return false;
    }
    Tree child = state.getPath().getLeaf();
    for (TreePath path = state.getPath().getParentPath(); path != null;
        path = path.getParentPath()) {
      Tree parent = path.getLeaf();
      if (parent instanceof ParenthesizedTree
          || parent instanceof BinaryTree && isString(ASTHelpers.getType(parent), state)) {
        child = parent;
        continue;
      }
      if (!(parent instanceof MethodInvocationTree)) {
        return false;
      }
      MethodInvocationTree call = (MethodInvocationTree) parent;
      Symbol callee = ASTHelpers.getSymbol(call);
      return call.getArguments().contains(child) && callee != null
          && ASTHelpers.isSubtype(callee.owner.type, logger, state);
    }
    return false;
  }
}
