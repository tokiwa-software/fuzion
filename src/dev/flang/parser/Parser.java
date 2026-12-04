/*

This file is part of the Fuzion language implementation.

The Fuzion language implementation is free software: you can redistribute it
and/or modify it under the terms of the GNU General Public License as published
by the Free Software Foundation, version 3 of the License.

The Fuzion language implementation is distributed in the hope that it will be
useful, but WITHOUT ANY WARRANTY; without even the implied warranty of
MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the GNU General Public
License for more details.

You should have received a copy of the GNU General Public License along with The
Fuzion language implementation.  If not, see <https://www.gnu.org/licenses/>.

*/

/*-----------------------------------------------------------------------
 *
 * Tokiwa Software GmbH, Germany
 *
 * Source of class Parser
 *
 *---------------------------------------------------------------------*/

package dev.flang.parser;

import java.nio.file.Path;
import java.util.Optional;

import dev.flang.ast.*;

import dev.flang.util.Errors;
import dev.flang.util.FuzionConstants;
import dev.flang.util.List;
import dev.flang.util.SourcePosition;
import dev.flang.util.SourceRange;
import dev.flang.util.StringHelpers;


/**
 * Parser performs the syntactic analysis of Fuzion source code.
 *
 * @author Fridtjof Siebert (siebert@tokiwa.software)
 */
public class Parser extends Lexer
{


  /*-------------------------  classes / enums  -------------------------*/


  static enum FormalOrActual
  {
    formal,
    actual,
    both
  }


  /**
   * Exception used for control flow to exit a call.
   */
  static class GiveUp extends RuntimeException
  {

    /**
     * Pre-allocated instance of {@code GiveUp}
     */
    static final GiveUp _INSTANCE_ = new GiveUp();

  };


  /*----------------------------  constants  ----------------------------*/


  /**
   * Different kinds of opening / closing brackets
   */
  static final Parens PARENS   = new Parens( Token.t_lparen  , Token.t_rparen   );
  static final Parens BRACES   = new Parens( Token.t_lbrace  , Token.t_rbrace   );
  static final Parens BRACKETS = new Parens( Token.t_lbracket, Token.t_rbracket );
  static final Parens ANGLES   = new Parens( "<"             , ">"              );


  /*----------------------------  variables  ----------------------------*/


  /**
   * Whether to allow the usage of the {@code set} keyword.
   *
   * Controlled by the {@code -XenableSetKeyword} option to {@code fz}, if false, the
   * parser will throw an {@code illegalUseOfSetKeyword} error when encountering
   * the {@code set} keyword.
   */
  public static boolean ENABLE_SET_KEYWORD = false;

  /**
   * Whether to allow the usage of the {@code native} keyword.
   *
   * Controlled by the {@code -XenableNativeKeyword} option to {@code fz}, if false,
   * the parser will throw an {@code illegalUseOfNativeKeyword} error when encountering
   * the {@code native} keyword.
   */
  public static boolean ENABLE_NATIVE_KEYWORD = false;

  /**
   * Are we parsing for the language server and thus need to
   * be more tolerant for incomplete source code?
   */
  private final boolean _isLanguageServer;


  /**
   * Indentation reference points of the surrounding ternary expression, or
   * {@code null} if we are not parsing a chained ternary expression.
   */
  private TernaryRefs _ternaryRefs = null;


  /*--------------------------  constructors  ---------------------------*/


  /**
   * Create a parser for the given file or byte array
   */
  public Parser(Path fname, byte[] sf, boolean isLanguageServer)
  {
    super(fname, sf);
    this._isLanguageServer = isLanguageServer;
  }


  /**
   * Fork this parer, used by fork().
   */
  private Parser(Parser original)
  {
    super(original);
    this._isLanguageServer = original._isLanguageServer;
    this._ternaryRefs = original._ternaryRefs;
  }


  /*-----------------------------  methods  -----------------------------*/


  /**
   * Fork this parser, i.e., allow speculative parsing without changing the
   * state of the current parser.
   *
   * @return a new parser instance for the same file and at the same position as
   * this.
   */
  Parser fork()
  {
    return new Parser(this);
  }


  /**
   * Convert current stack trace into a String that contains a list of the names
   * of rules that led to a parsing error.
   *
   * Ex., this might result in
   *
   *   "semi, exprs (69 times), block, impl, feature, unit"
   *
   * if a semicolon was expected after parsing 69 expressions in a block in the
   * impl of a feature in a unit.
   */
  static String parseStack()
  {
    StringBuilder sb = new StringBuilder();
    String lastMethod = null;
    int count = 0;
    for(StackTraceElement el: new Throwable().getStackTrace())
      {
        if (el.getClassName().equals(Parser.class.getName()))
          {
            String m = el.getMethodName();
            if (count != 0 && !m.equals(lastMethod))
              {
                sb.append(sb.length() == 0 ? "" : ", ")
                  .append(lastMethod)
                  .append(count > 1 ? " (" + StringHelpers.times(count) + ")" : "");
                count = 0;
              }
            if (!m.equals("parseStack") &&
                !m.equals("parserDetail") &&
                !m.startsWith("lambda$"))
              {
                count++;
                lastMethod = m;
              }
          }
      }
    if (count != 0)
      {
        sb.append(sb.length() == 0 ? "" : ", ")
          .append(lastMethod);
      }
    return sb.toString();
  }


  /**
   * Create a detail message including the parse stack for a syntax error when
   * parsing the given rule.
   *
   * @param currentRule the rule that found an error.
   */
  static String parserDetail(String currentRule)
  {
    return "While parsing: " + currentRule + ", parse stack: " + parseStack();
  }


  /**
   * Parse a unit, i.e., exprs followed by Token.t_eof.
   *
unit        : block EOF
            ;
   */
  public List<Expr> unit()
  {
    var result = block();
    if (!Errors.any())
      {
        match(Token.t_eof, "Unit");
      }
    return result._expressions;
  }


  /**
   * Parse zero or more semicolons
   *
semiOrFlatLF: semi
            | LF
            ;

   */
  void semiOrFlatLF()
  {
    int last = lastTokenPos();
    if (last < 0 || lineNum(last) == lineNum(tokenPos()))
      {
        match(Token.t_semicolon, "semicolon or flat line break");
      }
    semi();
  }


  /**
   * Parse zero or more semicolons
   *
semi        : SEMI semi
            |
            ;

   */
  void semi()
  {
    while (current() == Token.t_semicolon)
      {
        next();
      }
  }


  /**
   * Parse a feature:
   *
feature     : modAndNames routOrField
            ;
modAndNames : visibility
              modifiers
              featNames
            ;
   */
  FList feature()
  {
    var pos = tokenSourcePos();
    var v = visibility();
    var m = modifiers();
    var n = featNames();
    return routOrField(pos, new List<Feature>(), v, m, n, 0);
  }


  /**
   * Parse routOrField:
   *
   * Note that this fork()s the parser repeatedly in case several feature names
   * are declared given as parameter n.
   *
   *
routOrField : routine
            | field
            ;
routine     : formArgsOpt
              returnType
              effects
              inherits
              contract
              implRout
            ;
field       : returnType
              contract
              implFldOrRout
            ;
   */
  FList routOrField(SourcePosition pos, List<Feature> l, Visi v, int m, List<List<ParsedName>> n, int i)
  {
    var name = n.get(i);
    var p2 = (i+1 < n.size()) ? fork() : null;
    var forkAtFormArgs = isEmptyFormArgs() ? null : fork();
    var a = formArgsOpt(false);
    var r = returnType();
    var eff = effects();
    var hasType = r instanceof FunctionReturnType;
    var inh = inherits();
    Contract c = contract(forkAtFormArgs);
    Impl p;

    if (a.isEmpty() &&
        eff == UnresolvedType.NONE &&
        inh.isEmpty())
      {
        p = implFldOrRout(hasType, l, (n.size() > 1) ? i : FuzionConstants.NO_SELECT, n.size());
      }
    else
      {
        if (n.size() > 1)
          {
            AstErrors.destructuringNonFields(pos, n);
          }

        p = implRout(hasType);
      }

    l.add(new Feature(v, m, r, name, a, inh, c, p, eff));

    return p2 == null
      ? new FList(l)
      : p2.routOrField(pos, l, v, m, n, i+1);
  }


  /**
   * Check if the current position starts a feature declaration, and not an expr
   * such as a call.  Does not change the position of the parser.
   *
   * @return true iff a feature declaration should be parsed.
   */
  boolean isFeaturePrefix()
  {
    return
      isNonEmptyVisibilityPrefix() ||
      isModifiersPrefix() ||
      (isNamePrefix(false, true) && !isAnonymousPrefix() || current() == Token.t_type) && fork().skipFeaturePrefix();
  }


  /**
   * Check if the current position starts a feature declaration, and not an expr
   * such as a call. Skip part of the declaration.
   *
   * @return true iff the next token(s) start a feature
   */
  boolean skipFeaturePrefix()
  {
    do
      {
        if (!skipQual())
          {
            return false;
          }
      }
    while (skipComma());
    return switch (skipFormArgsNotActualArgs())
      {
      case formal -> true;
      case actual -> false;
      default -> {
        if (isNonFuncReturnTypePrefix())
          {
            yield true;
          }
        var p = fork();
        yield
          (!p.isTypePrefix() || p.skipType(true, true)) &&
          (!p.isOperator("!") || p.skipEffects()) &&
          p.skipInherits() &&
          (p.isContractPrefix() ||
            p.isImplPrefix());
      }
      };
  }


  /**
   * Parse visibility
   *
visibility  : visiFlag
            |
            ;
visiFlag    : "private" colon "module"
            | "private" colon "public"
            | "private"
            | "module" colon "public"
            | "module"
            | "public"
            ;
  */
  Visi visibility()
  {
    Visi v = Visi.UNSPECIFIED;
    if (isNonEmptyVisibilityPrefix())
      {
        if (skip(Token.t_private)) {
          if (skipColon())
            {
              if (skip(Token.t_module))
                {
                  v = Visi.PRIVMOD;
                }
              else if (skip(Token.t_public))
                {
                  v = Visi.PRIVPUB;
                }
              else
                {
                  syntaxError(tokenPos(), "'module' or 'public' after 'private :'", "visibility");
                }
            }
          else
            {
              v = Visi.PRIV;
            }
        }
        else if (skip(Token.t_module)) {
          if (skipColon())
            {
              if (skip(Token.t_public))
                {
                  v = Visi.MODPUB;
                }
              else
                {
                  syntaxError(tokenPos(), "'public' after 'module :'", "visibility");
                }
            }
          else
            {
              v = Visi.MOD;
            }
        }
        else if (skip(Token.t_public    )) { v = Visi.PUB; }
        else                            { throw new Error();     }
      }
    return v;
  }

  /**
   * Check if the current position starts non-empty visibility flags.  Does not
   * change the position of the parser.
   *
   * @return true iff visibility flags are found
   */
  boolean isNonEmptyVisibilityPrefix()
  {
    switch (current())
      {
      case t_private     :
      case t_module      :
      case t_public      : return true;
      default         : return false;
      }
  }


  /**
   * Parse qualified name
   *
qual        : "type" dot namequal
            | "universe" dot namequal
            | namequal
            ;
namequal    : name dot qual
            | name
            ;
   */
  List<ParsedName> qual(boolean mayBeAtMinIndent)
  {
    List<ParsedName> result = new List<>();
    do
      {
        if (skip(mayBeAtMinIndent, Token.t_type))
          {
            result.add(new ParsedName(tokenSourceRange(), FuzionConstants.TYPE_NAME));
            dot();
          }
        else if (skip(mayBeAtMinIndent, Token.t_universe))
          {
            result.add(new ParsedName(tokenSourceRange(), FuzionConstants.UNIVERSE_NAME));
            dot();
          }
        result.add(name(mayBeAtMinIndent, false));
        mayBeAtMinIndent = false;
      }
    while (skipDot());
    return result;
  }


  /**
   * Check if the current position is a 'qual'. If so, skip the 'qual'.
   *
   * @return true iff the next token(s) form 'qual', otherwise no 'qual' was
   * found and the parser/lexer is at an undefined position.
   */
  boolean skipQual()
  {
    if (skip(Token.t_type))
      {
        return skipDot() && skipQual();
      }
    else if (skip(Token.t_universe))
      {
        return skipDot() && skipQual();
      }
    else if (skipName())
      {
        return !skipDot() || skipQual();
      }
    return false;
  }


  /**
   * Parse name
   *
name        : IDENT                            // all parts of name must be in same line
            | opName
            | "ternary" QUESTION COLON
            | "index" LBRACKET ".." RBRACKET
            | "index" LBRACKET RBRACKET
            | "set" LBRACKET RBRACKET
            | "set" IDENT
            ;
   *
   * @return the parsed name, Errors.ERROR_STRING if current location could not be identified as a name.
   */
  ParsedName name()
  {
    return name(false, false);
  }
  ParsedName name(boolean mayBeAtMinIndent, boolean ignoreError)
  {
    var result = ParsedName.ERROR_NAME;
    int pos = tokenPos();
    if (isNamePrefix(mayBeAtMinIndent, false))
      {
        var oldLine = sameLine(line());
        switch (current(mayBeAtMinIndent))
          {
          case t_ident  : result = ignoreError ? ParsedName.DUMMY
                                               : new ParsedName(tokenSourceRange(), identifier(mayBeAtMinIndent));
                          next();
                          break;
          case t_infix  :
          case t_infix_right:
          case t_prefix :
          case t_postfix: result = opName(mayBeAtMinIndent, ignoreError);  break;
          case t_ternary:
            {
              next();
              if (skip(Token.t_question))
                {
                  if (skipColon())
                    {
                      result = new ParsedName(sourceRange(pos), "ternary ? :");
                    }
                  else if (!ignoreError)
                    {
                      syntaxError(pos, "':' after 'ternary ?'", "name");
                    }
                }
              else if (!ignoreError)
                {
                  syntaxError(pos, "'? :' after 'ternary'", "name");
                }
              break;
            }
          case t_index  :
            {
              next();
              if (!ignoreError || current() == Token.t_lbracket)
                {
                  match(Token.t_lbracket, "name: index");
                  var dotdot = skip("..");
                  if (!ignoreError || current() == Token.t_rbracket)
                    {
                      match(Token.t_rbracket, "name: index");
                      result = new ParsedName(sourceRange(pos),
                                              dotdot ? FuzionConstants.FEATURE_NAME_INDEX_DOTDOT
                                                     : FuzionConstants.FEATURE_NAME_INDEX);
                    }
                }
              break;
            }
          case t_set    :
            {
              next();
              if (current() == Token.t_lbracket)
                {
                  match(Token.t_lbracket, "name: set");
                  if (!ignoreError || current() == Token.t_rbracket)
                    {
                      match(Token.t_rbracket, "name: set");
                      result = new ParsedName(sourceRange(pos), FuzionConstants.FEATURE_NAME_INDEX_ASSIGN);
                    }
                }
              else if (current() == Token.t_ident)
                {
                  var id = identifier();
                  match(Token.t_ident, "name: set");
                  result = new ParsedName(sourceRange(pos), id + " =");
                }
              else if (!ignoreError)
                {
                  if (ENABLE_SET_KEYWORD)
                    {
                      syntaxError(pos, "'[ ]' or identifier after 'set'", "name");
                    }
                  else
                    {
                      syntaxError(pos, "'[ ]' after 'set'", "name");
                    }
                }
              break;
            }
          default: throw new Error(current(mayBeAtMinIndent).toString());
          }
        sameLine(oldLine);
      }
    else if (_isLanguageServer)
      {
        result = new ParsedName(sourcePos(), "");
      }
    else if (!ignoreError)
      {
        syntaxError(pos, "identifier name, infix/prefix/postfix operator, 'ternary ? :', 'index' or 'set' name", "name");
      }
    return result;
  }


  /**
   * Check if the current position starts name.  Does not change the position of
   * the parser.
   *
   * @return true iff the next token(s) start a name
   */
  boolean isNamePrefix()
  {
    return isNamePrefix(false, false);
  }
  boolean isNamePrefix(boolean mayBeAtMinIndent, boolean allowUniverseQualifier)
  {
    switch (current(mayBeAtMinIndent))
      {
      case t_ident      :
      case t_infix      :
      case t_infix_right:
      case t_prefix     :
      case t_postfix    :
      case t_ternary    :
      case t_index      :
      case t_set        : return true;
      case t_universe   : return allowUniverseQualifier;
      default           : return false;
      }
  }


  /**
   * Check if the current position has a name and skip it.
   *
   * @return true iff the next token(s) form a name.
   */
  boolean skipName()
  {
    boolean result = isNamePrefix();
    if (result)
      {
        return name(false, true) != ParsedName.ERROR_NAME;
      }
    return result;
  }


  /**
   * Parse opName
   *
opName      : "infix"       OPERATOR
            | "infix_right" OPERATOR
            | "prefix"      OPERATOR
            | "postfix"     OPERATOR
            ;
   *
   * @param ignoreError to not report an error but just return
   * Errors.ERROR_STRING in case we did not find 'op'.
   *
   * @param mayBeAtMinIndent
   *
   */
  ParsedName opName(boolean mayBeAtMinIndent, boolean ignoreError)
  {
    int pos = tokenPos();
    String inPrePost = current(mayBeAtMinIndent).keyword();
    next();
    String res = operatorOrError();
    if (!ignoreError || res != Errors.ERROR_STRING)
      {
        match(Token.t_op, "infix/infix_right/prefix/postfix name");
        res = inPrePost + " " + res;
      }
    return new ParsedName(sourceRange(pos), res);
  }


  /**
   * Parse modifiers flags
   *
modifiers   : modifier modifiers
            |
            ;
modifier    : "redef"
            | "fixed"
            ;
   *
   * @return logically or'ed set of FuzionConstants.MODIFIER_* constants found.
   */
  int modifiers()
  {
    int ms = 0;
    int pos = tokenPos();
    while (isModifiersPrefix())
      {
        int m;
        int p2 = tokenPos();
        switch (current())
          {
          case t_redef       : m = FuzionConstants.MODIFIER_REDEFINE    ; break;
          case t_fixed       : m = FuzionConstants.MODIFIER_FIXED       ; break;
          default            : throw new Error();
          }
        if ((ms & m) != 0)
          {
            Errors.error(sourcePos(pos),
                         "Syntax error: modifier '"+current().keyword()+"' specified repeatedly.",
                         "Within one feature declaration, each modifier may at most appear once.\n" +
                         "Second occurrence of modifier at " + sourcePos(p2) + "\n" +
                         "Parse stack: " + parseStack());
          }
        ms = ms | m;
        next();
      }
    return ms;
  }


  /**
   * Check if the current position starts non-empty modifiers flags.  Does not
   * change the position of the parser.
   *
   * @return true iff the next token(s) start a name
   */
  boolean isModifiersPrefix()
  {
    switch (current())
      {
      case t_redef       :
      case t_fixed       : return true;
      default            : return false;
      }
  }


  /**
   * Parse featNames
   *
featNames   : qual (COMMA featNames
                   |
                   )
            ;
   */
  List<List<ParsedName>> featNames()
  {
    var result = new List<List<ParsedName>>(qual(true));
    while (skipComma())
      {
        result.add(qual(true));
      }
    return result;
  }


  /**
   * Parse optional formal argument list. Result is empty List in case no formArgs is found.
   *
   * @param forPreOrPostCondition if true, the redefine modifier will be removed
   * since pre or post features are not redefined.
   *
formArgsOpt : formArgs
            |
            ;
   */
  List<AbstractFeature> formArgsOpt(boolean forPreOrPostCondition)
  {
    return isEmptyFormArgs() ? new List<AbstractFeature>()
                             : formArgs(forPreOrPostCondition);
  }


  /**
   * Parse optional formal argument list. Result is true in case no formArgs is found.
   */
  boolean isEmptyFormArgs()
  {
    return
      current() != Token.t_lparen ||
      fork().skipType(false,
                      false); // result type such as '(i32)->bool' or
                              // '(a,b)|(c,d)|()' is parsed as resulttype, but
                              // a type in parentheses like '(list i32)', '(a,
                              // b i32)' is parsed as an args list.
  }



  /**
   * Parse formal argument list
   *
formArgs    : LPAREN argLst RPAREN
            ;
argLst      : argList
            |
            ;
argList     : argument ( COMMA argList
                       |
                       )
            ;
argument    : visibility
              modifiers
              argNames
              argType
            ;
argType     : COLON type
            | "..." COLON type
            | type
            | type "..."
            |
            ;
   */
  List<AbstractFeature> formArgs(boolean forPreOrPostCondition)
  {
    return bracketTermWithNLs(PARENS, "formArgs",
                              () -> {
                                var result = new List<AbstractFeature>();
                                do
                                  {
                                    Visi v = visibility();
                                    int m = modifiers();
                                    if (forPreOrPostCondition)
                                      {
                                        m = m & ~FuzionConstants.MODIFIER_REDEFINE;
                                      }
                                    var n = argNames();
                                    AbstractType t;
                                    Impl i;
                                    var isTypePar = false;
                                    if (skipColon())
                                      {
                                        isTypePar = true;
                                        i = Impl.EXPLICIT_TYPE_PARAMETER;
                                        t = type();
                                      }
                                    else if (splitSkip("..."))
                                      {
                                        isTypePar = true;
                                        i = Impl.TYPE_PARAMETER_OPEN;
                                        matchOperator(":", "argType");
                                        t = type();
                                      }
                                    else if (isTypePrefix())
                                      {
                                        i = Impl.FIELD;
                                        var ut = type();
                                        if (splitSkip("..."))
                                          {
                                            ut.setFollowedByDots();
                                          }
                                        t = ut;
                                      }
                                    else
                                      {
                                        i = null; // alloc one instance of Impl for each arg since they contain state
                                        t = null;
                                      }
                                    for (var s : n)
                                      {
                                        if (s != ParsedName.ERROR_NAME)
                                          {
                                            result.add(
                                              new Feature(
                                                  s._pos,
                                                  forPreOrPostCondition && !isTypePar ? Visi.PRIV : v,
                                                  m,
                                                  t,
                                                  s._name,
                                                  Contract.EMPTY_CONTRACT,
                                                  i == null ? new Impl(s._pos, null, Impl.Kind.FieldActual): i
                                              )
                                            );
                                          }
                                      }
                                  }
                                while (skipComma());
                                return result;
                              },
                              () -> new List<AbstractFeature>()
                              );
  }


  /**
   * Check if the current position is a formArgs and skip it if this is the
   * case.
   *
   * @return true iff the next token(s) form a formArgs, otherwise no caseField
   * was found and the parser/lexer is at an undefined position.
   */
  boolean skipFormArgs()
  {
    return skipBracketTermWithNLs(PARENS, () -> {
        var result = true;
        if (isNonEmptyVisibilityPrefix() || isModifiersPrefix() || isArgNamesPrefix())
          {
            do
              {
                visibility();
                modifiers();
                result =
                  skipArgNames() &&
                    skipColon()      ? skipType()                // type par
                  : splitSkip("...") ? skipColon() && skipType() // open type par
                  : skipType()       ? splitSkip("...") || true  // value argument, maybe with open type
                  :                    true;                     // value argument with inferred type
              }
            while (result && skipComma());
          }
        return result;
      });
  }


  /**
   * Check if the current position is a formArgs or an actualArgs.  Changes the
   * position of the parser: In case the Tokens encountered could be parsed both
   * as formArgs or as actualArgs, skip them and return FormalOrActual.both.
   *
   * Otherwise, this will stop parsing at an undefined position and return
   * FormalOrActual.formal or FormalOrActual.actual, depending on whether formal
   * or actual arguments were found.
   *
   * @return FormalOrActual.formal/actual if this could be decided,
   * FormalOrActual.both if both could be parsed.
   */
  FormalOrActual skipFormArgsNotActualArgs()
  {
    var result = new FormalOrActual[] { FormalOrActual.both };
    var sr = isEmptyFormArgs() ||
      skipBracketTermWithNLs(PARENS, () -> {
        if (currentAtMinIndent() != Token.t_rparen)
          {
            do
              {
                if (isNonEmptyVisibilityPrefix() || isModifiersPrefix())
                  {
                    result[0] = FormalOrActual.formal;
                    return false;
                  }
                do
                  {
                    if (!isArgNamesPrefix())
                      {
                        result[0] = FormalOrActual.actual;
                        return false;
                      }
                    skipName();
                  }
                while (skipComma());
                if (skipColon())
                  {
                    skipType();
                    result[0] = FormalOrActual.both;
                  }
                else if (splitSkip("..."))
                  {
                    if (skipColon())
                      {
                        skipType();
                      }
                    result[0] = FormalOrActual.formal;
                  }
                // tolerate missing type here
                else if ((skipType() || true) && skipDot())
                  {
                    splitSkip("...");
                  }
              }
            while (skipComma());
          }
        if (currentAtMinIndent() != Token.t_rparen)
          {
            result[0] = FormalOrActual.actual;
            return false;
          }
        return true;
      });
    if (CHECKS) check
      (sr || result[0] != FormalOrActual.both); // in case skipBracketTerm failed, we better have a decision.
    return result[0];
  }


  /**
   * Parse argNames
   *
argNames    : name ( COMMA argNames
                   |
                   )
            ;
   */
  List<ParsedName> argNames()
  {
    List<ParsedName> result = new List<>(name());
    while (skipComma())
      {
        result.add(name());
      }
    return result;
  }


  /**
   * Check if the current position starts argNames.  Does not change the
   * position of the parser.
   *
   * @return true iff the next token(s) start argNames
   */
  boolean isArgNamesPrefix()
  {
    return isNamePrefix();
  }


  /**
   * Check if the current position is an argNames and skip it if this is the
   * case.
   *
   * @return true iff the next token(s) form an argNames, otherwise no argNames
   * was found and the parser/lexer is at an undefined position..
   */
  boolean skipArgNames()
  {
    boolean result;
    do
      {
        result = skipName();
      }
    while (result && skipComma());
    return result;
  }


  /**
   * Parse returnType
   *
returnType  : boundType
            | "ref"
            |
            ;
   */
  ReturnType returnType()
  {
    return
      isType()          ? new FunctionReturnType(boundType()) :
      skip(Token.t_ref) ? RefType.INSTANCE
                        : NoType .INSTANCE;
  }


  /**
   * Parse effects
   *
effects     : EXCLAMATION oneTypeList
            |
            ;
EXCLAMATION : "!"
            ;
   */
  List<AbstractType> effects()
  {
    var result = UnresolvedType.NONE;
    if (skip('!'))
      {
        result = oneTypeList();
      }
    return result;
  }


  /**
   * Check if the current position is an effects and if so, skip it
   *
   * @return true iff the next token(s) start a constructor return type,
   * otherwise no functionReturnType was found and the parser/lexer is at an
   * undefined position.
   */
  boolean skipEffects()
  {
    return skip('!') && skipOneTypeList();
  }


  /**
   * Check if the current position starts a returnType that is not a
   * FunctionReturnType.  Does not change the position of the parser.
   *
   * @return true iff the next token(s) start a constructor return type.
   */
  boolean isNonFuncReturnTypePrefix()
  {
    return current() == Token.t_ref;
  }


  /**
   * Check if the current position is a returnType that is not a
   * FunctionReturnType and skip it if this is the case.
   *
   * @return true iff the next token(s) start a constructor return type,
   * otherwise no functionReturnType was found and the parser/lexer is at an
   * undefined position.
   */
  boolean skipNonFuncReturnType()
  {
    return skip(Token.t_ref);
  }


  /**
   * Check if the current position starts a returnType.  Does not change the
   * position of the parser.
   *
   * @return true iff the next token(s) start a returnType.
   */
  boolean isReturnTypePrefix()
  {
    return isTypePrefix() || isNonFuncReturnTypePrefix();
  }


  /**
   * Parse optional inherits clause
   *
inherits    : inherit
            |
            ;
   */
  List<AbstractCall> inherits()
  {
    return isInheritPrefix() ? inherit() : new List<>();
  }


  /**
   * Check if the current position is a, possibly empty, inherits. If so, skip
   * it.
   *
   * @return true iff the next token(s) are an inherits clause and were skipped.
   *
   */
  boolean skipInherits()
  {
    // NOTE: this uses skipCallList instead of skipPureCallList
    // that the parser does not throw syntax errors when testing for isFeaturePrefix
    // for `debug` in expressions like: `pre debug: u128.this ≤ i8.max.as_u128`
    return !skipColon() || skipInheritanceCallList();
  }


  /**
   * Parse inherit clause
   *
inherit     : COLON inheritanceCallList
            ;
   */
  List<AbstractCall> inherit()
  {
    matchOperator(":", "inherit");
    return inheritanceCallList();
  }


  /**
   * Check if the current position starts an inherit.  Does not change the
   * position of the parser.
   *
   * @return true iff the next token(s) start an inherit.
   */
  boolean isInheritPrefix()
  {
    return isOperator(':');
  }


  /**
   * Parse inheritanceCallList
   *
inheritanceCallList    : inheritanceCall ( COMMA inheritanceCallList
                                         |
                                         )
                       ;
   */
  List<AbstractCall> inheritanceCallList()
  {
    var result = new List<AbstractCall>(inheritanceCall());
    while (skipComma())
      {
        result.add(inheritanceCall());
      }
    return result;
  }


  /**
   * Check if the current position is an inheritanceCallList. If so, skip it.
   *
   * @return true iff the next token(s) are an inheritanceCallList.
   */
  boolean skipInheritanceCallList()
  {
    var result = skipInheritanceCall();
    while (result && skipComma())
      {
        result = skipInheritanceCall();
      }
    return result;
  }


  /**
   * True if the current position matches an inheritance call and skip it.
   */
  private boolean skipInheritanceCall()
  {
    return operatorExpr() instanceof AbstractCall;
  }


  /**
   * Parse an inheritanceCall
   *
inheritanceCall    : call0
                   | expr
                   ;
   */
  private AbstractCall inheritanceCall()
  {
    var result = call0();
    if (!(result instanceof AbstractCall))
      {
        result = expr();
        if (!(result instanceof AbstractCall))
          {
            var pos = result != null ? result.pos().bytePos() : bytePos();
            syntaxError(pos, "Expected inheritance call.", "Found other expression.");
            return Call.ERROR;
          }
      }
    return (AbstractCall) result;
  }


  /**
   * Parse pure or non-pure call depending on {@code pure} argument.
   *
   * @param target the target of the call or null if none.
   *
call        : name actualArgs callTail
            ;
   */
  Expr call(Expr target)
  {
    var n = name();
    Call result;
    var skippedDot = false;
    if (skipDot())
      {
        if (current() == Token.t_numliteral)
          {
            result = select(target, n._name);
          }
        else
          {
            result = new ParsedCall(target, n);
            skippedDot = true;
          }
      }
    else
      {
        var l = actualArgs();
        result = new ParsedCall(target, n, l);
      }

    // replace calls with erroneous name by ParsedCall.ERROR.
    result = n == ParsedName.ERROR_NAME ? ParsedCall.ERROR : result;

    return callTail(skippedDot, result);
  }


  /**
   * Parse indexcall
   *
indexCall   : LBRACKET actualCommas RBRACKET indexTail
            ;
indexTail   : ":=" exprInLine
            |
            ;
   */
  Call indexCall(Expr target)
  {
    Call result;
    do
      {
        SourcePosition pos = tokenSourceRange();
        var l = bracketTermWithNLs(BRACKETS, "indexCall", () -> actualCommas(true));
        String n = FuzionConstants.FEATURE_NAME_INDEX;
        if (skip(":="))
          {
            l.add(exprInLine());
            n = FuzionConstants.FEATURE_NAME_INDEX_ASSIGN;
          }
        if (l.isEmpty())
          { // In case result is Function, avoid automatic conversion `a[i]`
            // into `a[i].call`
            l = ParsedCall.NO_PARENTHESES;
          }
        result = new ParsedCall(target, new ParsedName(pos, n), l);
        target = result;
      }
    while (!ignoredTokenBefore() && current() == Token.t_lbracket);
    return result;
  }


  /**
   * Parse callTail
   *
   * @param skippedDot true if a dot was already skipDot()ed.
   *
   * @param target the target of the call
   *
callTail    : indexCall callTail
            | dotCall
            |
            ;
   */
  Expr callTail(boolean skippedDot, Expr target)
  {
    Expr result = target;
    if (!skippedDot && !ignoredTokenBefore() && current() == Token.t_lbracket)
      {
        result = callTail(false, indexCall(result));
      }
    else if (skippedDot || skipDot())
      {
        result = dotCall(target);
      }
    return result;
  }


  /**
   * Parse dotCall
   *
   * @param target the target of the call
   *
dotCall     : dot call   callTail
            | dot "env"  callTail
            | dot "type" callTail
            | dot "this" callTail
            | dot select callTail
            ;
   */
  Expr dotCall(Expr target)
  {
    Expr result;
    if (skip(Token.t_env))
      {
        AbstractType t = target.asParsedType();
        if (t == null)
          {
            AstErrors.noValidLHSInExpression(target, ".env");
            t = Types.t_ERROR;
            result = Call.ERROR;
          }
        else
          {
            result = callTail(false, new ParsedCall(Call.typeAsValue(sourceRange(target.pos()), t), new ParsedName(sourceRange(target.pos()), "from_env")));
          }
      }
    else if (skip(Token.t_type))
      {
        target.setSourceRange(sourceRange(target.sourceRange()));
        AbstractType t = target.asParsedType();
        if (t == null)
          {
            AstErrors.noValidLHSInExpression(target, ".type");
            t = Types.t_ERROR;
            result = Call.ERROR;
          }
        else
          {
            result = callTail(false, Call.typeAsValue(sourceRange(target.pos()), t));
          }
      }
    else if (skip(Token.t_this))
      {
        var q = target.asQualifier();
        if (q == null)
          {
            AstErrors.qualifierExpectedForDotThis(target);
            result = Call.ERROR;
          }
        else
          {
            result = callTail(false, new This(q));
          }
      }
    else if (current() == Token.t_numliteral)
      {
        result = callTail(false, select(target, null));
      }
    else
      {
        result = call(target);
      }
    return result;
  }


  /**
   * Parse select clause
   *
select    : NUM_LITERAL
          ;
   */
  private Call select(Expr target, String name)
  {
    var result = Call.ERROR;
    var literalPos = tokenSourceRange();
    var lit = skipNumLiteral()._originalString;
    // NYI: CLEANUP: ugly, change lexer?
    try
      {
        var dotIdx = lit.indexOf(".");
        if (dotIdx >= 0)
          {
            var s0 = Integer.parseUnsignedInt(lit.substring(0, dotIdx));
            var s1 = Integer.parseUnsignedInt(lit.substring(dotIdx+1, lit.length()));
            result = new Select(literalPos, new Select(literalPos, target, name, s0), null, s1);
          }
        else
          {
            result = new Select(literalPos, target, name, Integer.parseUnsignedInt(lit));
          }
      }
    catch (NumberFormatException nfe)
      {
        AstErrors.illegalSelect(literalPos, lit);
      }
    return result;
  }


  /**
   * Parse typeList
   *
typeList    : type ( COMMA typeList
                   |
                   )
            ;
   */
  List<AbstractType> typeList()
  {
    List<AbstractType> result = new List<>(type());
    while (skipComma())
      {
        result.add(type());
      }
    return result;
  }



  /**
   * Parse oneTypeList
   *
oneTypeList : onetype ( COMMA oneTypeList
                      |
                      )
            ;
   */
  List<AbstractType> oneTypeList()
  {
    List<AbstractType> result = new List<>(onetype());
    while (skipComma())
      {
        result.add(onetype());
      }
    return result;
  }


  /**
   * Check if the current position has typeList and skip it.
   *
   * @return true iff the next token(s) form typeList, otherwise no typeList was
   * found and the parser/lexer is at an undefined position.
   */
  boolean skipTypeList()
  {
    boolean result = skipType(false, true);
    while (skipComma())
      {
        result = result && skipType(false, true);
      }
    return result;
  }


  /**
   * Check if the current position has simpleTypeList and skip it.
   *
   * @return true iff the next token(s) form typeList, otherwise no typeList was
   * found and the parser/lexer is at an undefined position.
   */
  boolean skipOneTypeList()
  {
    boolean result = skipOneType(true, true);
    while (skipComma())
      {
        result = result && skipOneType(true, true);
      }
    return result;
  }


  /**
   * Parse actualArgs
   *
actualArgs  : actualSpaces
            | LPAREN actualCommas RPAREN
            ;
   */
  List<Expr> actualArgs()
  {
    return (ignoredTokenBefore() || current() != Token.t_lparen)
      ? actualSpaces()
      : bracketTermWithNLs(PARENS, "actualArgs", () -> actualCommas(true));
  }


  /**
   * Replace Tokens t_*Limit by t_eof.
   */
  Token limitToEOF(Token t)
  {
    return switch (t)
      {
      case t_indentationLimit,
           t_lineLimit       ,
           t_spaceOrSemiLimit,
           t_commaLimit      ,
           t_colonLimit      ,
           t_barLimit        -> Token.t_eof;
      default                -> t;
      };
  }


  /**
   * Does the current symbol end a list of space separated actual arguments to a
   * call.
   *
   * @param atMinIndent the indentation used for the actuals, null if none.
   *
   * @return true if the next symbol ends actual arguments or in!=null and the
   * next symbol is not properly indented.
   */
  boolean endsActuals(boolean atMinIndent)
  {
    return
      // The `.` in `f a b c .xyz` ends actuals `a b c` immediately;
      //
      current(atMinIndent) == Token.t_period ||

      // the multi-line case
      //
      //    f a b c
      //      .xyz
      //
      // will stop the actual arguments after `c` due to `t_spaceOrSemiLimit` and will be parsed as
      //
      //   (f a b c).xyz
      //

      switch (limitToEOF(current(atMinIndent)))
      {
      case t_semicolon       ,
           t_comma           ,
           t_rparen          ,
           t_rbracket        ,
           t_lbrace          ,
           t_rbrace          ,
           t_is              ,
           t_pre             ,
           t_post            ,
           t_invariant       ,
           t_if              ,
           t_then            ,
           t_else            ,
           t_for             ,
           t_do              ,
           t_while           ,
           t_until           ,
           t_stringPD        ,
           t_stringPQ        ,
           t_stringPP        ,
           t_question        ,
           t_eof             -> true;

      case t_op            ->
        {
          if (// !ignoredTokenBefore(): We have an operator '-' like this
              // 'f-xyz', 'f- xyz', i.e, stuck to the called function, we do not
              // parse it as part of the args.
              !ignoredTokenBefore() ||

              // ignoredTokenBefore() and ignoredTokenAfter(): An operator '-'
              // like this 'f a b - xyz', so the arg list ends with 'b' and '-'
              // will be parsed as an infix operator on 'f a b' and 'xyz'.
              ignoredTokenAfter())
            {
              yield true;
            }
          else
            { // ignoredTokenBefore() and !ignoredTokenAfter(): An operator '-'
              // like this '(... f a b -)', so the arg list ends with 'b' and '-'
              // will be parsed as an postfix operator on 'f a b' (see #2272).
              var f = fork();
              f.next();
              yield f.endsActuals(atMinIndent);
            }
        }

      // No more actuals if we have a string continuation as in "value $x is
      // ok" for the string after '$x' or in "bla$(f a b)blub" for the string
      // after 'f a b'.
      default              -> isContinuedString(current(atMinIndent));
      };
  }


  /**
   * Parse actualCommas
   *
   * @param endAtComma true to treat {@code x, v->2*v} as two actuals {@code x} and {@code v->2*v}
   * instead of one {@code (x,v)->2*v}.
   *
   * NYI: CLEANUP: It might be better to omit the case endAtComma==true and to always
   * parse the case {@code x, v->2*v} as one actual.
   *
actualCommas: actualSome
            |
            ;
actualSome  : operatorExpr          // may not contain {@code ,} unless enclosed in { }, [ ], or ( ).
              actualMore
            ;
actualMore  : COMMA actualSome
            |
            ;
   */
  List<Expr> actualCommas(boolean endAtComma)
  {
    var result = new List<Expr>();
    if (current() != Token.t_rparen   &&
        current() != Token.t_rbracket   )
      {
        do
          {
            var oldEAc = endAtComma(endAtComma);   /* see #3798 for an example where this is necessary: a call `f(x, v->2*v)` */
            result.add(operatorExpr());
            endAtComma(oldEAc);
          }
        while (skipComma());
      }
    return result;
  }


  /**
   * Parse space separated actual arguments
   *
actualSpaces: actualSpace actualSpaces
            |
            ;
   */
  List<Expr> actualSpaces()
  {
    List<Expr> result = ParsedCall.NO_PARENTHESES;
    if (ignoredTokenBefore() && !endsActuals(false))
      {
        var in = new Indentation("actualSpaces");
        result = new List<>();
        while (!endsActuals(!result.isEmpty()) && in.ok())
          {
            if (!result.isEmpty() && !ignoredTokenBefore())
              {
                syntaxError(tokenPos(), "white space between space separated actual arguments", "actualSpaces");
              }
            result.add(actualSpace());
            in.next();
          }
        in.end();
      }
    return result;
  }


  /**
   * A bracketTerm
   *
bracketTerm : brblock
            | klammer
            | inlineArray
            ;
   */
  Expr bracketTerm()
  {
    if (PRECONDITIONS) require
      (current() == Token.t_lbrace   ||
       current() == Token.t_lparen   ||
       current() == Token.t_lbracket   );

    var c = current();
    switch (c)
      {
      case t_lbrace  : return block(true);
      case t_lparen  : return klammer();
      case t_lbracket: return inlineArray();
      default: throw new Error("Unexpected case: "+c);
      }
  }


  /**
   * An actual that ends in white space or semicolon unless enclosed in { }, [ ], or ( ).
   *
actualSpace :  operatorExpr         // no white space or semicolon unless enclosed in { }, [ ], or ( ).
            ;

   */
  Expr actualSpace()
  {
    var eas = endAtSpaceOrSemi(tokenPos());
    var result = operatorExpr();
    endAtSpaceOrSemi(eas);
    return result;
  }


  /**
   * An expr that does not exceed a single line unless it is enclosed by { } or
   * ( ).
   *
exprInLine  : operatorExpr   // within one line
            ;
   */
  Expr exprInLine()
  {
    var oldLine = sameLine(line());
    var result = operatorExpr();
    sameLine(oldLine);
    return result;
  }


  /**
   * Parse
   *
operatorExpr: opExpr
              ( QUESTION exprNoColon COLON expr
              | QUESTION casesBars
              |
              )
            ;
exprNoColon : operatorExpr          // may not contain {@code :} unless enclosed in { }, [ ], or ( ).
            ;
  */
  Expr operatorExpr()
  {
    var refs = _ternaryRefs;
    _ternaryRefs = null;
    try
      {
        Expr result = opExpr();
        if (current() == Token.t_question)
          {
            SourcePosition pos = tokenSourcePos();
            checkQuestionIndentation(refs, result, pos);
            var i = new Indentation("operatorExpr");
            skip(Token.t_question);
            var f0 = fork();
            if (f0.isCasesAndNotExpr())
              {
                result = new Match(pos, result, casesBars(i));
              }
            else
              {
                i.ok();
                var eac = endAtColon(true);
                Expr f = operatorExpr();
                endAtColon(eac);
                i.end();
                SourcePosition colonPos = tokenSourcePos();
                var isColon = currentNoLimit() == Token.t_op && asString(tokenPos(), tokenEndPos()).equals(":");
                if (isColon && current() == Token.t_op)
                  {
                    if (startsNewLine(colonPos.bytePos()))
                      {
                        checkColonIndentation(refs, pos, colonPos);
                      }
                    next();
                  }
                else
                  {
                    matchOperator(":", "expr of the form >>a ? b : c<<");
                  }
                _ternaryRefs = new TernaryRefs(pos, colonPos);
                Expr g = operatorExpr();
                result = f == Call.ERROR || g == Call.ERROR ? Call.ERROR : new ParsedCall(result, new ParsedName(result.pos().rangeTo(g.pos().byteEndPos()), "ternary ? :"), new List<>(f, g));
              }
          }
        return result;
      }
    finally
      {
        _ternaryRefs = refs;
      }
  }


  /**
   * Does the token at the given position start a new line, i.e., is it on a
   * different line than the end of the previous token?
   */
  boolean startsNewLine(int pos)
  {
    var lastEnd = lastTokenEndPos();
    return lastEnd >= 0 && lineNum(lastEnd) != lineNum(pos);
  }


  /**
   * Indentation reference points of a ternary expression.  The '?' and ':' of
   * a ternary expression are the reference points for the '?' and ':' of a
   * chained ternary in its false branch.
   */
  static class TernaryRefs
  {
    final SourcePosition _questionPos;
    final SourcePosition _colonPos;

    TernaryRefs(SourcePosition questionPos, SourcePosition colonPos)
    {
      _questionPos = questionPos;
      _colonPos = colonPos;
    }

    /**
     * Does the given column match one of this ternary's reference points?
     */
    boolean allows(int column)
    {
      return column == _questionPos.column() || column == _colonPos.column();
    }
  }


  /**
   * Check indentation of the '?' of a ternary expression.
   *
   * @param refs reference points of the surrounding ternary, null if none
   *
   * @param left the expression to the left of the '?'
   *
   * @param pos position of the '?'
   */
  void checkQuestionIndentation(TernaryRefs refs, Expr left, SourcePosition pos)
  {
    if (refs == null)
      {
        if (startsNewLine(pos.bytePos()) && pos.column() <= left.pos().column())
          {
            Errors.indentationProblemEncountered(pos, left.pos(),
              "When " + Errors.skw("?") + " is not in the same line as its condition, it must be indented deeper than the condition.");
          }
      }
    else
      {
        // A condition that continues in the same line where the surrounding
        // ':' ended may put its '?' anywhere in that line.  Everything else is
        // part of a chained ternary and must be aligned with the reference
        // points of the surrounding ternary.
        var inline = lineNum(left.pos().bytePos()) == refs._colonPos.line() &&
                     !startsNewLine(pos.bytePos());
        if (!inline && !refs.allows(pos.column()))
          {
            Errors.indentationProblemEncountered(pos, refs._questionPos,
              "When " + Errors.skw("?") + " is part of a chained ternary, it must be aligned with "
              + Errors.skw("?") + " or " + Errors.skw(":") + " of the surrounding ternary expression.");
          }
      }
  }


  /**
   * Check indentation of a ':' that starts a new line.
   *
   * @param refs reference points of the surrounding ternary, null if none
   *
   * @param questionPos position of the '?' of this ternary
   *
   * @param pos position of the ':'
   */
  void checkColonIndentation(TernaryRefs refs, SourcePosition questionPos, SourcePosition pos)
  {
    var column = pos.column();
    if (column != questionPos.column() &&
        (refs == null || !refs.allows(column)))
      {
        Errors.indentationProblemEncountered(pos, questionPos,
          "When " + Errors.skw(":") + " is not in the same line as its " + Errors.skw("?")
          + ", it must be aligned with the " + Errors.skw("?")
          + (refs == null ? "." : " or " + Errors.skw(":") + " of the surrounding ternary expression."));
      }
  }


  /**
   * Parse opExpr
   *
opExpr      : opsOpt term opsTail callTail
            | OPERATOR
            ;
opsOpt      : ops
            |
            ;
   */
  Expr opExpr()
  {
    Expr result;
    int pos = tokenPos();
    var oe = new OpExpr();
    if (current() == Token.t_op && !isOperator("=>"))
      {
        ops(oe);
      }
    if (oe.size() != 1 || isTermPrefix(true))
      {
        oe.add(term());
        result = opsTail(oe);
        result.setSourceRange(sourceRange(pos));
      }
    else
      {
        result = new Partial(sourceRange(pos), oe.op(0)._text);
      }
    return result;
  }


  /**
   * Parse ops -- not empty sequence of operators
   *
   * @param oe OpExpr instance the ops()s should be added to
   *
   * @return true iff last OPERATOR has white space before
   *
ops         : OPERATOR
            | OPERATOR ops
            ;
   */
  boolean ops(OpExpr oe)
  {
    var result = false;
    do
      {
        result = ignoredTokenBefore();
        oe.add(new Operator(tokenSourceRange(), operator(), ignoredTokenBefore(), ignoredTokenAfter()));
        match(Token.t_op, "op");
      }
    while (current() == Token.t_op && !isOperator("=>"));
    return result;
  }


  /**
   * Parse opsTail -- optional additional ops and terms
   *
   * @param oe OpExpr instance the ops()s should be added to
   *
opsTail     : opsTerms callTail
            ;
opsTerms    : ops
            | ops term opsTerms
            |
            ;
   */
  Expr opsTail(OpExpr oe)
  {
    while (current() == Token.t_op && !isOperator("=>"))
      {
        var spaceBeforeLastOperator = ops(oe);
        if (isTermPrefix(spaceBeforeLastOperator))
          {
            oe.add(term());
          }
      }
    return callTail(false, oe.toExpr());
  }


  /**
   * Parse klammer is either a single parenthesized expression or a tuple
   *
klammer     : LPAREN block RPAREN
            | tuple
            | tuple lambda
            ;
   */
  Expr klammer()
  {
    Expr res;
    var f = fork();
    try
      {
        var forked_t = f.tuple();
        if (f.isLambdaPrefix())                  // a lambda expression
          {
            // a little overkill: we first permit an arbitrary tuple, just to later
            // extract either the argument names or types.
            res = lambda(tuple());
          }
        else if (forked_t.size() != 1)
          {
            res = new ParsedTuple(tokenSourceRange(), tuple());
          }
        else
          {
            // NYI: UNDER DEVELOPMENT: This case of a single operatorExpr in parentheses is parsed slightly different than
            // a block.  Would be good to avoid the special handling here and always use the `else` case below.
            //
            // in particular:
            //
            //   _ := ("bla"
            //          + "blub")           # NYI: BUG: #5543: as block, causes indentation error
            //   _ := (a).this              # as block, causes qualifier expected for '.this' expression.
            //
            // I suggest the cases `(a,b -> unit)` and `(a).this` should be
            // supported when parsing a block in parentheses, while the indentation
            // problem is maybe acceptable to cause an error.
            //
            res = tuple().get(0);
            if (res instanceof ParsedOperatorCall oc)
              { // disable chained boolean optimization:
                oc.putInParentheses();
              }
          }
      }
    catch (GiveUp _)
      {
        res = bracketTermWithNLs(PARENS, "klammer",
                                 () -> block(),
                                 () -> emptyBlock());
      }
    return res;
  }


  /**
   * Parse tuple, return null in case this is not a tuple, but a block (leaving
   * the Parser instance in an undefined state).
   *
   * @throws GiveUp in case this is not a tuple but has to be parsed as a block
   * in parentheses.
   *
tuple       : LPAREN actualCommas RPAREN
            ;
   */
  List<Expr> tuple()
  {
    return bracketTermWithNLs(PARENS, "klammer",
                              () -> {
                                var l = actualCommas(false);
                                if (currentAtMinIndent() != Token.t_rparen ) // there is more, so this might be a block
                                  {
                                    throw GiveUp._INSTANCE_;
                                  }
                                return l;
                              },
                              () -> new List<Expr>() // default for `()` is an empty tuple
                              );
  }


  /**
   * Parse the right hand side of a lambda expression including the {@code ->}.
   *
lambda      : "->" block
            ;
   */
  Expr lambda(List<Expr> n)
  {
    var pos = tokenPos();
    splitOperator("->");
    matchOperator("->", "lambda");
    var startPos = n.isEmpty() ? pos : n.getFirst().pos().bytePos();
    var b = block();
    return new Function(sourceRange(startPos), n, b);
  }


  /**
   * Check if the current position starts a lambda.  Does not change the
   * position of the parser.
   *
   * @return true iff the next token(s) start a plainLambda.
   */
  boolean isLambdaPrefix()
  {
    return splitOperator("->");
  }


  /**
   * Parse a simple lambda expression, i.e., one without parentheses around the
   * arguments.
   *
plainLambda : argNames lambda
            ;
   */
  Expr plainLambda()
  {
    return lambda(argNames().map2(n -> new ParsedCall(n)));
  }


  /**
   * Check if the current position starts a plainLambda.  Does not change the
   * position of the parser.
   *
   * @return true iff the next token(s) start a plainLambda.
   *
   */
  boolean isPlainLambdaPrefix()
  {
    var f = fork();
    return f.skipArgNames() && f.isLambdaPrefix();
  }


  /**
   * Parse inlineArray
   *
inlineArray : LBRACKET RBRACKET
            | LBRACKET cmaSepElmts RBRACKET
            | LBRACKET semiSepElmts RBRACKET
            ;
cmaSepElmts : operatorExpr addCmaElmts
            ;
addCmaElmts : COMMA cmaSepElmts
            | COMMA
            |
            ;
semiSepElmts: operatorExpr addSemiElmts
            ;
addSemiElmts: SEMI semiSepElmts
            | SEMI
            |
            ;
   */
  Expr inlineArray()
  {
    SourcePosition pos = tokenSourcePos();
    var elements = new List<Expr>();
    bracketTermWithNLs(BRACKETS, "inlineArray",
                       () -> {
                        if (current() != Token.t_rbracket)
                          {
                            elements.add(operatorExpr());
                          }
                        var sep = current();
                        var s = sep;
                        var p1 = tokenPos();
                        boolean reportedMixed = false;
                        while ((s == Token.t_comma || s == Token.t_semicolon) && skip(s))
                          {
                            if (current() != Token.t_rbracket)
                              {
                                elements.add(operatorExpr());
                              }
                            s = current();
                            if ((s == Token.t_comma || s == Token.t_semicolon) && s != sep && !reportedMixed)
                              {
                                AstErrors.arrayInitCommaAndSemiMixed(pos, sourcePos(p1), tokenSourcePos());
                                reportedMixed = true;
                              }
                          }
                        return Void.TYPE;
                       },
                       () -> Void.TYPE);
    return new InlineArray(pos, elements);
  }


  /**
   * Parse term
   *
term        : simpleterm callTail
            | dotCall   // if white space before last OPERATOR, i.e.,
                        // {@code 1.. ∀ .is_even} is fully parsed as opExpr while
                        // {@code 1.. .filter %%2} returns {@code x..}, which becomes the
                        // target in a call {@code (x..).filter %%2}
            ;
simpleterm  : bracketTerm
            | stringTerm
            | NUM_LITERAL
            | match
            | loop
            | ifexpr
            | callOrFeatOrThis
            ;
   */
  Expr term()
  {
    int pos = tokenPos();
    var result = skipDot()
      ? Partial.dotCall(tokenSourcePos(), a -> dotCall(a))
      : switch (current()) // even if this is t_lbrace, we want a term to be indented, so do not use currentAtMinIndent().
      {
      case t_lbrace, t_lparen, t_lbracket ->  bracketTerm();
      case t_numliteral -> {
                             var l = skipNumLiteral();
                             var m = l.mantissaValue();
                             var b = l.mantissaBase();
                             var d = l.mantissaDotAt();
                             var e = l.exponent();
                             var eb = l.exponentBase();
                             var o = l._originalString;
                             yield new NumLiteral(sourceRange(pos), o, b, m, d, e, eb);
                           }
      case t_match     -> match();
      case t_for,
           t_variant,
           t_while,
           t_do        -> loop();
      case t_if        -> ifexpr();
      default          -> {
                            if (isStartedString(current()))
                              {
                                yield stringTerm(null, Optional.empty());
                              }
                            else
                              {
                                var res = callOrFeatOrThis();
                                if (res == null)
                                  {
                                    syntaxError(pos, "term (lbrace, lparen, lbracket, fun, string, integer, old, match, or name)", "term");
                                    res = Call.ERROR;
                                  }
                                yield res;
                              }
                          }
      };
    result = callTail(false, result);
    if (result != Call.ERROR)
      {
        result.setSourceRange(sourceRange(pos));
      }
    return result;
  }


  /**
   * Parse stringTerm
   *
stringTerm  : '&quot;any chars&quot;'
            | '&quot; any chars &dollar;' IDENT stringTermD
            | '&quot; any chars&dollar;(' block stringTermB
            ;
stringTermD : 'any chars&quot;'
            | 'any chars&dollar;' IDENT stringTermD
            | 'any chars&dollar;(' block stringTermB
            ;
stringTermB : ')any chars&quot;'
            | ')any chars&dollar;' IDENT stringTermD
            | ')any chars&dollar;(' block stringTermB
            ;
  */
  Expr stringTerm(Expr leftString, Optional<Integer> multiLineIndentation)
  {
    return relaxLineAndSpaceLimit(() -> {
        Expr result = leftString;
        var t = current();
        if (isString(t))
          {
            var end = tokenEndPos();
            var ps = string(multiLineIndentation);
            var str = Errors.isSyntaxErrorPosition(sourcePos(end))
              ? Call.ERROR
              : new StrConst(tokenSourcePos().rangeTo(end), ps.v0());
            result = concatString(tokenSourcePos(), leftString, str);
            next();
            if (isPartialString(t))
              {
                var old = setMinIndent(-1);
                var b = block();
                result = stringTerm(concatString(tokenSourcePos(), result, b), ps.v1());
                setMinIndent(old);
              }
          }
        else
          {
            Errors.expectedStringContinuation(tokenSourcePos(), currentAsString());
          }
        return result;
      });
  }


  /**
   * Concatenate two strings using a call to 'infix +' on the first string given
   * the second as an argument.
   *
   * @param string1 an expression or null in cas string2 should be the result
   *
   * @param string2 an expression that is not null.
   *
   * @return a call to 'infix +' on string1 with string2 as an argument, or, if
   * string1 is null, just string2.
   */
  Expr concatString(SourcePosition pos, Expr string1, Expr string2)
  {
    return string1 == null ? string2 : new ParsedCall(string1, new ParsedName(pos, "infix +"), new List<>(string2));
  }


  /**
   * Check if the current position starts a term that is not a loop.  Does not change the position
   * of the parser.
   *
   * @param mayBeDotCall true if this may be a {@code dotCall} (which is forbidden
   * in opExpr after operator stuck at previous operand like {@code (x)++ .bla}.
   *
   * @return true iff the next token(s) start a term.
   */
  boolean isTermPrefix(boolean mayBeDotCall)
  {
    switch (current()) // even if this is t_lbrace, we want a term to be indented, so do not use currentAtMinIndent().
      {
      case t_lparen    :
      case t_lbracket  :
      case t_lbrace    :
      case t_numliteral:
      case t_if        :
      case t_match     : return true;
      case t_for       :
      case t_do        :
      case t_while     : return false;
      default          :
        return
          mayBeDotCall && isDot()
          || isStartedString(current())
          || isNamePrefix()      // Matches call
          || isAnonymousPrefix() // matches anonymous inner feature declaration
          ;
      }
  }


  /**
   * Parse match
   *
match       : "match" exprInLine        cases
            | "match" exprInLine BRACEL cases BRACER
            ;
   */
  Expr match()
  {
    return relaxLineAndSpaceLimit(() -> {
        SourcePosition pos = tokenSourcePos();
        match(Token.t_match, "match");
        Expr e = exprInLine();
        var c = optionalBrackets(BRACES, "cases",() -> cases());
        // missing match cases are checked for when resolving types
        return new Match(pos, e, c);
      });
  }


  /**
   * Parse cases
   *
cases       : '|' casesBars
            | casesNoBars
            ;
casesNoBars : caze semiOrFlatLF casesNoBars
            |
            ;
   */
  List<AbstractCase> cases()
  {
    var in = new Indentation("cases");
    List<AbstractCase> result;
    if (skip('|'))
      {
        result = casesBars(in);
      }
    else
      {
        result = new List<AbstractCase>();
        while (!endOfExprs() && in.ok())
          {
            result.add(caze());
            if (!endOfExprs())
              {
                semiOrFlatLF();
              }
            in.next();
          }
        in.end();
      }
    return result;
  }


  /**
   * Parse casesBars
   *
   * @param in the Indentation instance created at the position of '?' or at
   * current position (for a 'match'-expression).
   *
casesBars   : caze                  // may not contain {@code |} unless enclosed in { }, [ ], or ( ).
              ( '|' casesBars
              |
              )
            ;
   */
  List<AbstractCase> casesBars(Indentation in)
  {
    List<AbstractCase> result = new List<>();
    while (!endOfExprs() && in.ok())
      {
        if (!result.isEmpty())
          {
            matchOperator("|", "cases");
          }
        var eab = endAtBar(true);
        result.add(caze());
        endAtBar(eab);
        in.next();
      }
    in.end();
    return result;
  }


  /**
   * Parse caze
   *
caze        : ( caseFldDcl
              | caseTypes
              | caseStar
              )
            ;
caseFldDcl  : IDENT type caseBlock
            ;
caseTypes   : typeList   caseBlock
            ;
caseStar    : STAR       caseBlock
            ;
   */
  Case caze()
  {
    SourcePosition pos = tokenSourcePos();
    if (skip('*'))
      {
        return new Case(pos, caseBlock());
      }
    else if (isCaseFldDcl())
      {
        String n = identifier();
        match(Token.t_ident, "caseFldDcl");
        return new Case(pos, type(), n, caseBlock());
      }
    else
      {
        return new Case(pos, typeList(), caseBlock());
      }
  }


  /**
   * Parse caseBlock
   *
caseBlock   : ARROW          // if followed by '|'
            | ARROW block    // if block does not start with '|'
            ;
   */
  Block caseBlock()
  {
    matchOperator("=>", "caseBlock");
    var oldLine = sameLine(-1);
    var bar = current() == Token.t_barLimit;
    sameLine(oldLine);
    return bar ? emptyBlock()
               : block();
  }


  /**
   * Check if the current position starts a caseField.  Does not change the
   * position of the parser.
   *
   * @return true iff the next token(s) start a caseField.
   */
  boolean isCaseFldDcl()
  {
    return
      (current() == Token.t_ident) &&
      fork().skipCaseFldDcl();
  }


  /**
   * Check if the current position can be parsed as a caseField and skip it if
   * this is the case.
   *
   * @return true iff a caseField was found and skipped, otherwise no caseField
   * was found and the parser/lexer is at an undefined position.
   */
  boolean skipCaseFldDcl()
  {
    return
      skip(Token.t_ident) &&
      skipTypeFollowedByArrow();
  }


  /**
   * Check if the current position starts a caze and not an expr.  Does not
   * change the position of the parser.
   *
   * @return true iff the next token(s) start a caze and not an expr.
   */
  boolean isCasesAndNotExpr()
  {
    return fork().skipCazePrefix();
  }


  /**
   * Check if the current position is starts caze and not an expr and skip an
   * unspecified part of it.
   *
   * @return true iff a cause was found
   */
  boolean skipCazePrefix()
  {
    return
      skip('*') && isOperator("=>") ||
      isCaseFldDcl() ||
      skipTypeList() && isOperator("=>");
  }


  /**
   * Parse block
   *
block       : exprs
            | brblock
            ;
brblock     : BRACEL exprs BRACER
            ;
   */
  Block block() { return block(false); }
  Block block(boolean newScope)
  {
    var p0 = lastTokenEndPos();
    var p1 = tokenPos();
    var b = optionalBrackets(BRACES, "block", () -> new Block(newScope, exprs()));
    var p2 = lastTokenEndPos();
    b.setSourceRange(sourceRange(p0, p1, p2));
    return b;
  }


  Block emptyBlock()
  {
    if (PRECONDITIONS) require
      (lastTokenEndPos() >= 0);

    var b = new Block();
    var p0 = lastTokenEndPos();
    b.setSourceRange(sourceRange(p0, p0+1));
    return b;
  }

  /**
   * As long as this is false and we make progress, we try to parse more
   * expressions within exprs.
   */
  boolean endOfExprs()
  {
    var t = limitToEOF(currentAtMinIndent());
    return switch (t)
      {
      case
        t_comma,
        t_rbrace,
        t_rparen,
        t_rbracket,
        t_until,
        t_then,
        t_else,
        t_eof -> true;
      default -> isContinuedString(t);
      };
  }


  /**
   * Parse exprs
   *
exprs       : expr semiOrFlatLF exprs
            |
            ;
   */
  List<Expr> exprs()
  {
    List<Expr> l = new List<>();
    var in = new Indentation("exprs");
    while (!endOfExprs() && in.ok())
      {
        Expr e = expr();
        if (e instanceof FList fl)
          {
            l.addAll(fl._list);
          }
        else
          {
            l.add(e);
          }
        if (!endOfExprs())
          {
            semiOrFlatLF();
          }
        in.next();
      }
    in.end();
    return l;
  }


  /**
   * Class to handle a block of indented code.  The code should follow this pattern:
   *
   * <pre>{@code
   *    var in = new Indentation("ebnf rule");
   *    while (!curTokenWouldTerminateListInSingleLine() && in.ok())
   *      {
   *        ... parse element ...
   *      }
   *    in.end();
   * }</pre>
   */
  class Indentation
  {
    final String _rule;     // the EBNF rule this indentation is for
    boolean mayIndent;
    int oldSameLine;
    int firstPos;           // source position of the first element
    int firstIndent  = -1;  // indentation of the first element,              -1 if indentation has not started (yet)
    int oldIndentPos = -1;  // original minIndent()  to be restored by end(), -1 if indentation has not started (yet)
    int oldEAS       = -1;  // original endAtSpace() to be restored by end(), -1 if indentation has not started (yet)
    int okLineNum    = -1;  // line number of last call to ok(), -1 at beginning
    int okPos        = -1;  // position    of last call to ok(), -1 at beginning
    SemiState oldSemiSt = SemiState.CONTINUE; // the semicolon state, it is used to detect ambiguous semicolons

    /**
     * Create new Indentation
     *
     * @param rule the EBNF rule that required indentation,
     */
    Indentation(String rule)
    {
      _rule = rule;
      mayIndent      = !isRestrictedToLine();
      firstPos       = tokenPos();
      if (lastTokenPos() >= 0 && lineNum(lastTokenPos()) == line())  // code starts without LF, so set line limit to find end of line in next()
        {
          oldSameLine    = sameLine(line());
          next();
        }
      else
        {
          oldSameLine    = sameLine(-1);
          startIndent();
        }
    }

    /**
     * Check if a previously not indented line will be indented now. This is the
     * case for code like
     *
     *    for i := 0, i+1
     *        x in arr
     *
     * where the first line will be parsed as a 'sameLine', while the second
     * will be turned into an indented line.
     */
    void next()
    {
      if (mayIndent && current() == Token.t_lineLimit && indent(tokenPos()) >= indent(firstPos))
        {
          startIndent();
        }
    }

    /**
     * start indentation, used internally by constructor and next().
     */
    private void startIndent()
    {
      sameLine(-1);
      firstIndent  = indent(firstPos);
      oldEAS       = endAtSpaceOrSemi(Integer.MAX_VALUE);
      oldIndentPos = setMinIndent(tokenPos());
      oldSemiSt    = semiState(SemiState.CONTINUE);
    }


    /**
     * Is indentation still ok, i.e, we are still in the same line or in a new
     * line that is properly indented. Also checks if we have made progress, so
     * repeated calls to ok() will cause errors.
     */
    boolean ok()
    {
      var lastPos = okPos;
      okPos = tokenPos();
      var progress = lastPos < okPos;
      if (CHECKS) check
        (Errors.any() || progress);
      var ok = progress;
      if (ok && firstIndent != -1)
        {
          ok = firstIndent > indent(oldIndentPos); // new indentation must be deeper
          // Check indentation once per line: okLineNum is the line of the last
          // ok() call. Also treat a token as a continuation, not a new line, if
          // it starts on the line where the previous token ended, even if that
          // previous token started on an earlier line (e.g. a multiline string).
          if (ok && okLineNum != lineNum(okPos)
                 && lineNum(okPos) != lineNum(lastTokenEndPos()))
            { // a new line, so check its indentation:
              var curIndent = indent(okPos);
              if (firstIndent != curIndent)
                {
                  Errors.indentationProblemEncountered(tokenSourcePos(), sourcePos(firstPos), parserDetail(_rule));
                }
              setMinIndent(okPos);
              okLineNum = lineNum(okPos);
            }
        }
      return ok;
    }

    /**
     * Reset indentation to original level.
     */
    void end()
    {
      sameLine(oldSameLine);
      if (firstIndent != -1)
        {
          endAtSpaceOrSemi(oldEAS);
          setMinIndent(oldIndentPos);
          semiState(SemiState.CONTINUE);
        }
    }
  }


  /**
   * Get the indentation, i.e., the byte-column of the given pos, or 0 for pos==-1
   */
  int indent(int pos)
  {
    return pos >= 0 ? codePointIndentation(pos) : 0;
  }


  /**
   * Parse expr
   *
expr        : checkexpr
            | assign
            | feature
            | operatorExpr
            ;
   */
  Expr expr()
  {
    incrSemiState();
    var p0 = lastTokenEndPos();
    var p1 = tokenPos();
    var e =
      isCheckPrefix()       ? checkexpr()   :
      isAssignPrefix()      ? assign()      :
      isFeaturePrefix()     ? feature()     : operatorExpr();
    var p2 = lastTokenEndPos();
    e.setSourceRange(sourceRange(p0, p1, p2));
    decrSemiState();
    return e;
  }


  /**
   * Parse loop
   *
loop        : loopProlog loopBody loopEpilog
            |            loopBody loopEpilog
            | loopProlog loopBody
            |            loopBody
            | loopProlog          loopEpilog
            ;
loopProlog  : "for" indexVars "variant" exprInLine
            | "for" indexVars
            |                 "variant" exprInLine
            ;
loopBody    : "while" exprInLine      block
            | "while" exprInLine "do" block
            |                    "do" block
            ;
loopEpilog  : "until" exprInLine thenPart elseBlockOpt
            |                             elseBlock
            ;
   */
  Expr loop()
  {
    var surroundingIf = surroundingIf();
    var surroundingLoop = surroundingLoop();
    return relaxLineAndSpaceLimit(() -> {
        var pos = tokenSourcePos();
        if (surroundingLoop != null && surroundingLoop.line() == pos.line())
          {
            AstErrors.ambiguousLoops(pos, surroundingLoop);
          }
        surroundingLoop(pos); /* disallow nesting */
        var old = setMinIndent(tokenPos());
        List<Feature> indexVars  = new List<>();
        List<Feature> nextValues = new List<>();
        var hasFor   = skip(true, Token.t_for    ); if (hasFor) { indexVars(indexVars, nextValues); }
        var hasVar   = skip(true, Token.t_variant); var v   = hasVar              ? exprInLine()   : null;
                                                    var i   = hasFor || v != null ? invariant()    : null;
        var hasWhile = skip(true, Token.t_while  ); var w   = hasWhile            ? exprInLine()   : null;
        var hasDo    = skip(true, Token.t_do     ); var b   = hasWhile || hasDo   ? block()        : null;
        var hasUntil = skip(true, Token.t_until  ); var u   = hasUntil            ? exprInLine()   : null;
                                                    var ub  = hasUntil            ? thenPart() : null;
                                                    var ePos = tokenSourcePos();
                                                    var els1= fork().elseBlockOpt(surroundingIf, null, null, pos);
                                                    var els2= fork().elseBlockOpt(surroundingIf, null, null, pos);
                                                    var els =        elseBlockOpt(surroundingIf, null, null, pos);
        setMinIndent(old);
        if (!hasWhile && !hasDo && !hasUntil && els == null)
          {
            if (current() == Token.t_while ||
                current() == Token.t_do ||
                current() == Token.t_until)
              {
                Errors.indentationProblemEncountered(tokenSourcePos(), pos, parserDetail("loop"));
              }
            else
              {
                syntaxError(tokenPos(), "loopBody or loopEpilog: 'while', 'do', 'until' or 'else'", "loop");
              }
          }
        return new Loop(sourceRange(pos), indexVars, nextValues, v, i, w, b, u, ub, ePos, els, els1, els2).tailRecursiveLoop();
      });
  }


  /**
   * As long as this is false and we make progress, we try to parse more
   * expressions within exprs.
   */
  boolean endOfIndexVars()
  {
    return switch (limitToEOF(current(true)))
      {
      case
        t_comma,
        t_rbrace,
        t_rparen,
        t_rbracket,
        t_variant,
        t_while,
        t_do,
        t_until,
        t_else,
        t_eof -> true;
      default -> false;
      };
  }


  /**
   * Parse indexVars
   *
indexVars   : indexVar (semiOrFlatLF indexVars)
            |
            ;
   */
  void indexVars(List<Feature> indexVars, List<Feature> nextValues)
  {
    var in = new Indentation("indexVars");
    while (!endOfIndexVars() && in.ok())
      {
        indexVar(indexVars, nextValues);
        if (!endOfIndexVars())
          {
            semiOrFlatLF();
          }
        in.next();
      }
    in.end();
  }


  /**
   * Parse IndexVar
   *
indexVar    : visibility
              modifiers
              name
              ( type implFldInit nextValue
              |      implFldInit nextValue
              | type implFldIter
              |      implFldIter
              )
            ;
implFldIter : "in" exprInLine
            ;
nextValue   : COMMA exprInLine
            |
            ;
   */
  void indexVar(List<Feature> indexVars, List<Feature> nextValues)
  {
    Parser forked = fork();  // tricky: in case there is no nextValue, we
                             // re-parse the initial value expr and use it
                             // as nextValue
    Visi       v1  =        visibility();
    Visi       v2  = forked.visibility();
    int        m1  =        modifiers();
    int        m2  = forked.modifiers();
    var        n1  =        name();
    var        n2  = forked.name();
    boolean hasType = isType();
    ReturnType r1 = hasType ? new FunctionReturnType(       type()) : NoType.INSTANCE;
    ReturnType r2 = hasType ? new FunctionReturnType(forked.type()) : NoType.INSTANCE;
    Impl p1, p2;
    if (       skip(Token.t_in) &&
        forked.skip(Token.t_in)    )
      {
        p1 = new Impl(tokenSourcePos(),        exprInLine(), Impl.Kind.FieldIter);
        p2 = new Impl(tokenSourcePos(), forked.exprInLine(), Impl.Kind.FieldIter);
      }
    else
      {
        p1 =        implFldInit(hasType, null, -1, -1);
        p2 = forked.implFldInit(hasType, null, -1, -1);
        // up to here, this and forked parse the same, i.e, v1, m1, .. p1 is the
        // same as v2, m2, .. p2.  Now, we check if there is a comma, which
        // means there is a different value for the second and following
        // iterations:
        if (skipComma())
          {
            p2 = new Impl(tokenSourcePos(), exprInLine(), p2._kind);
          }
      }
    Feature f1 = new Feature(v1,m1,r1,new List<>(n1),new List<>(),new List<>(),Contract.EMPTY_CONTRACT,p1,null);
    Feature f2 = new Feature(v2,m2,r2,new List<>(n2),new List<>(),new List<>(),Contract.EMPTY_CONTRACT,p2,null);
    indexVars.add(f1);
    nextValues.add(f2);
  }


  /**
   * Check if the current position starts an indexVar declaration.  Does not
   * change the position of the parser.
   *
   * @return true iff an indexVar declaration should be parsed.
   */
  boolean isIndexVarPrefix()
  {
    var mi = setMinIndent(-1);
    var result =
      isNonEmptyVisibilityPrefix() ||
      isModifiersPrefix() ||
      isNamePrefix();
    setMinIndent(mi);
    return result;
  }


  /**
   * Parse ifexpr
   */
  Expr ifexpr()
  {
    return ifexpr(null);
  }

  /**
   * Parse ifexpr
   *
   * @param outerElse is this part of an {@code else if}, the position of {@code else}, otherwise {@code null}.
   *
ifexpr      : "if" exprInLine thenPart elseBlockOpt
            ;
   */
  Expr ifexpr(SourcePosition outerElse)
  {
    var surroundingIf = surroundingIf();
    var surroundingLoop = surroundingLoop();
    return relaxLineAndSpaceLimit(() -> {
        var pos = tokenSourcePos();
        surroundingIf(pos);

        var oldMinIdent = outerElse!=null ? null : setMinIndent(tokenPos()); // NYI: why?

        var l = line();
        boolean nestedIf = surroundingIf != null && surroundingIf.line() == l;

        match(Token.t_if, "ifexpr");

        Expr e = exprInLine();

        // semi error if in same line
        if (nestedIf && l == line()) {semiState(SemiState.ERROR);}

        var thn = current(true) == Token.t_then ? tokenSourcePos() : null;
        var b = thenPart();

        // reset if new line
        if (nestedIf && l != line()) {semiState(SemiState.CONTINUE);}

        var elPos = tokenSourcePos();

        // don't use 'if' as indentation reference if 'then' is indented less (e.g. when 'then' is aligned with 'else if')
        var ifPos = thn != null && pos.column() > thn.column() ? null : pos;

        // if not in the same line, 'else' must be aligned with either 'if', 'then' or 'else if'
        if (currentAtMinIndent() == Token.t_else && !(
            (thn != null       && (thn.line(  )     == elPos.line() || thn.column()       == elPos.column())) ||
            (outerElse != null && (outerElse.line() == elPos.line() || outerElse.column() == elPos.column())) ||
            (ifPos != null     && (ifPos.line()     == elPos.line() || ifPos.column()     == elPos.column())))
           )
          {
            var errPos = ifPos     != null ? ifPos     :
                         outerElse != null ? outerElse
                                           : thn;

            Errors.indentationProblemEncountered(tokenSourcePos(), errPos,
              "When " + Errors.skw("else") + " is not in the same line as " + Errors.skw("if")
              + ", it must be aligned with " + Errors.skw("if") + ", " + Errors.skw("then")
              + " or " + Errors.skw("else if") + ".") ;
          }

        surroundingIf(null);
        var els = elseBlockOpt(surroundingIf, surroundingLoop, pos, null);

        if (oldMinIdent != null) { setMinIndent(oldMinIdent); }

        return Match.createIf(sourceRange(pos), e, b,
          // do no use empty blocks as else blocks since the source position
          // of those block might be somewhere unexpected.
          els != null && els._expressions.size() > 0 ? els : null
        );
      });
  }


  /**
   * Parse thenPart
   *
thenPart    : "then" block
            |        block
            ;
   */
  Block thenPart()
  {
    skip(true, Token.t_then);
    return block();
  }


  /**
   * Helper for {@code elseBlockOpt}: Check if the three given positions are != null and
   * refer to the same line.
   *
   * @param p1 a position or null.
   *
   * @param p2 a position or null.
   *
   * @param p3 a position or null.
   *
   * @return true if p1, p2, p3 are all non-null and refer to the same source
   * code line().
   */
  private boolean allInSameLine(SourcePosition p1,
                                SourcePosition p2,
                                SourcePosition p3)
  {
    return
      p1 != null &&
      p2 != null &&
      p3 != null &&
      p1.line() == p2.line() &&
      p2.line() == p3.line();
  }


  /**
   * Parse elseBlockOpt
   *
   * @param surroundingIf position of surrounding {@code if} in case of nesting
   *
   * @param surroundingLoop position of surrounding loop in case of nesting
   *
   * @param thisIf if part of an {@code if}, the position
   *
   * @param thisLoop if part of a loop, the position
   *
elseBlockOpt: elseBlock
            |
            ;
elseBlock   : "else" block    // must not follow several if/loops in single line unless bracketing is used to disambiguate
            ;
   */
  Block elseBlockOpt(SourcePosition surroundingIf,
                     SourcePosition surroundingLoop,
                     SourcePosition thisIf,
                     SourcePosition thisLoop)
  {
    if (PRECONDITIONS) require
      ((thisIf != null) != (thisLoop != null));  // either thisIf or thisLoop is non-null

    Block result = null;
    var pos = tokenSourcePos();
    var elseLine = pos.line();
    if (skip(true, Token.t_else))
      {
        // produce error in case of ambiguity:
        if      (allInSameLine(surroundingIf  , thisIf  , pos)) { AstErrors.ambiguousIfIfElse  (pos, surroundingIf  , thisIf  ); }
        else if (allInSameLine(surroundingLoop, thisIf  , pos)) { AstErrors.ambiguousLoopIfElse(pos, surroundingLoop, thisIf  ); }
        else if (allInSameLine(surroundingIf  , thisLoop, pos)) { AstErrors.ambiguousIfLoopElse(pos, surroundingIf  , thisLoop); }

        // only use special handling for `else if` when they are in the same line
        // otherwise it is a normal else block that might contain an `if`
        if (thisIf != null && current() == Token.t_if && elseLine == tokenSourcePos().line())
          {
            result = new Block(false, new List<Expr>(ifexpr(pos)));
          }
        else
          {
            result = block();
          }
      }

    if (POSTCONDITIONS) ensure
      (result == null          ||
       result instanceof Block    );

    return result;
  }


  /**
   * Check if the current position starts an ifexpr.  Does not change the
   * position of the parser.
   *
   * @return true iff the next token(s) start an ifexpr.
   */
  boolean isIfPrefix()
  {
    return current() == Token.t_if;
  }


  /**
   * Parse checkexpr
   *
checkexpr   : "check" block
            ;
   */
  Expr checkexpr()
  {
    match(Token.t_check, "checkexpr");
    return Contract.asFault(Cond.from(block()), "checkcondition_fault");
  }


  /**
   * Check if the current position starts a checkexpr.  Does not change the
   * position of the parser.
   *
   * @return true iff the next token(s) start a checkexpr.
   */
  boolean isCheckPrefix()
  {
    return current() == Token.t_check;
  }


  /**
   * Parse assign
   *
assign      : "set" name ":=" exprInLine
            ;
   */
  Expr assign()
  {
    if (!ENABLE_SET_KEYWORD)
      {
        AstErrors.illegalUseOfSetKeyword(tokenSourcePos());
      }
    match(Token.t_set, "assign");
    var n = name();
    SourcePosition pos = tokenSourcePos();
    matchOperator(":=", "assign");
    return new Assign(pos, n, exprInLine());
  }


  /**
   * Check if the current position starts an assign.  Does not change the
   * position of the parser.
   *
   * @return true iff the next token(s) start an assign.
   */
  boolean isAssignPrefix()
  {
    return (current() == Token.t_set) && fork().skipAssignPrefix();
  }


  /**
   * Check if the current position starts an assign and skip an unspecified part
   * of it.
   *
   * @return true iff the next token(s) start an assign.
   */
  boolean skipAssignPrefix()
  {
    return skip(Token.t_set) && skipName() && isOperator(":=");
  }


  /**
   * Parse call or anonymous feature or this
   *
callOrFeatOrThis  : anonymous
                  | plainLambda
                  | call0
                  ;
   */
  Expr callOrFeatOrThis()
  {
    return
      isAnonymousPrefix()   ? anonymous()      : // starts with value/ref/:/fun/name
      isPlainLambdaPrefix() ? plainLambda()    : // x,y,z post result = x*y*z -> x*y*z
      call0();
  }


  /**
   * Parse call0
   *
call0             : universeCall
                  | call
                  ;
   */
  private Expr call0()
  {
    return current() == Token.t_universe     ? universeCall()   :
           isNamePrefix()                    ? call(null)         // starts with name
                                             : null;
  }


  /**
   * Parse universe
   *
   * Note that we do not allow {@code universe} which is not followed by {@code .}, i.e., it
   * is not possible to get the value of the {@code universe}.
   *
universe          : "universe"
                  ;
   */
  private Expr universe()
  {
    var pos = tokenSourcePos();
    match(Token.t_universe, "universe");
    return new Universe(pos);
  }


  /**
   * Parse universeCall
   *
   * Note that we do not allow {@code universe} which is not followed by {@code .}, i.e., it
   * is not possible to get the value of the {@code universe}.
   *
universeCall      : universe dot call
                  ;
   */
  Expr universeCall()
  {
    var universe = universe();
    dot();
    return call(universe);
  }


  /**
   * Parse anonymous
   *
anonymous   : "_"
              inherit
              "is"
              block
            ;
   */
  Expr anonymous()
  {
    var oldIndent = setMinIndent(tokenPos());
    var sl = sameLine(line());
    SourcePosition pos = tokenSourceRange();
    check(skipName());
    ReturnType r = RefType.INSTANCE; // NYI: UNDER DEVELOPMENT: value type
    var        i = inherit();
    if (i.size() > 1)
      {
        AstErrors.anonymousFeatureMustNotInheritFromMultiple(SourceRange.range(i), i);
      }
    match(Token.t_is, "anonymous");
    Block      b = block();
    var f = Feature.anonymous(pos, r, i, Contract.EMPTY_CONTRACT, b);
    var ca = new Call(SourceRange.range(new List<>(pos, b)), f);
    sameLine(sl);
    setMinIndent(oldIndent);
    return new Block(new List<>(f, ca));
  }


  /**
   * Check if the current position starts an anonymous.  Does not change the
   * position of the parser.
   *
   * @return true iff the next token(s) start an anonymous.
   */
  boolean isAnonymousPrefix()
  {
    var f = fork();
    return f.current() == Token.t_ident
      && f.identifier().equals("_")
      && f.skipName()
      && f.skipColon();
  }


  /**
   * Parse contract
   *
   * @param forkAtFormArgs in case the feature this contract belongs to has a
   * non-empty {@code formArgsOpt}, this must give a fork of the parser position
   * before the {@code formArgsOpt}. Otherwise, this can be null.
   *
contract    : require ensure
            ;
require     : "pre"        block    // may start at min indent
            | "pre" "else" block    // may start at min indent
            |
            ;
ensure      : "post"        block   // may start at min indent
            | "post" "then" block   // may start at min indent
            |
            ;
   */
  Contract contract(Parser forkAtFormArgs)
  {
    SourceRange prePos = null;
    SourceRange postPos = null;
    SourceRange hasElse = null;
    SourceRange hasThen = null;
    List<Cond> pre0 = null;
    List<Cond> pre1 = null;
    List<Cond> post = null;
    if (skip(true, Token.t_pre))
      {
        var oldSemiSt = semiState(SemiState.CONTINUE);
        var f = fork();              // NYI: REMOVE!
        f.skip(Token.t_else);        // NYI: REMOVE!
        pre1 = Cond.from(f.block()); // NYI: REMOVE!

        var p = lastTokenPos();
        hasElse = skip(Token.t_else) ? lastTokenSourceRange() : null;
        pre0 = Cond.from(block());
        prePos = sourceRange(p);
        semiState(oldSemiSt);
      }
    if (skip(true, Token.t_post))
      {
        var oldSemiSt = semiState(SemiState.CONTINUE);
        var p = lastTokenPos();
        hasThen = skip(Token.t_then) ? lastTokenSourceRange() : null;
        post = Cond.from(block());
        postPos = sourceRange(p);
        semiState(oldSemiSt);
      }
    return pre0 == null && post == null
      && false // NYI: We cannot use EMPTY_CONTRACT since we might need the last
               // argument, formArgs supplier, in case we inherit a contract:
      ? Contract.EMPTY_CONTRACT
      : new Contract(pre0, pre1, prePos,  hasElse,
                     post,       postPos, hasThen,
                     () -> forkAtFormArgs == null ? new List<AbstractFeature>()
                                                  : forkAtFormArgs.fork().formArgsOpt(true));
  }


  /**
   * Check if the current position starts a contract.  Does not change the
   * position of the parser.
   *
   * @return true iff the next token(s) start a contract.
   */
  boolean isContractPrefix()
  {
    return switch (currentAtMinIndent())
      {
      case t_pre, t_post -> true;
      default            -> false;
      };
  }



  /**
   * Parse invariant
   *
invariant   : "inv" block
            |
            ;
   */
  List<Cond> invariant()
  {
    List<Cond> result = null;
    if (skip(true, Token.t_invariant))
      {
        result = Cond.from(block());
      }
    return result;
  }


  /**
   * Parse implRout
   *
implRout    : ARROW "abstract"
            | ARROW "intrinsic"
            | ARROW "native"
            | "is" block
            | ARROW block
            ;
   */
  Impl implRout(boolean hasType)
  {
    SourcePosition pos = tokenSourcePos();
    Impl result;
    var has_is    = skip(true, Token.t_is);
    var has_arrow = !has_is && skip(true, "=>");
    if (hasType && has_is)
      {
        AstErrors.constructorWithReturnType(pos);
      }
    if      (has_arrow || has_is   ) { SemiState oldSemiSt = semiState(SemiState.END);
                                       result = switch(current())
                                         {
                                           case Token.t_abstract, Token.t_intrinsic, Token.t_native ->
                                             {
                                               if (current() == Token.t_native && !ENABLE_NATIVE_KEYWORD)
                                                 {
                                                   AstErrors.illegalUseOfNativeKeyword(pos);
                                                 }
                                               if (has_arrow)
                                                 {
                                                   yield skip(Token.t_abstract ) ? Impl.ABSTRACT  :
                                                         skip(Token.t_intrinsic) ? Impl.INTRINSIC :
                                                         skip(Token.t_native   ) ? Impl.NATIVE    : Impl.ERROR;
                                                 }
                                               else
                                                 {
                                                   AstErrors.unimplementedConstructor(tokenSourcePos(), current().toString());
                                                   next();
                                                   yield Impl.ERROR;
                                                 }
                                             }
                                           default ->
                                             {
                                               yield new Impl(pos, block(), has_is  ? Impl.Kind.Routine :
                                                                            hasType ? Impl.Kind.Routine
                                                                                    : Impl.Kind.RoutineDef);
                                             }
                                         };
                                       semiState(oldSemiSt); }
    else
      {
        syntaxError(tokenPos(), "'is', or '=>' in routine declaration", "implRout");
        result = Impl.ERROR;
      }
    return result;
  }


  /**
   * Parse implFldOrRout
   *
implFldOrRout   : implRout           // may start at min indent
                | implFldInit        // may start at min indent
                |
                ;
   */
  Impl implFldOrRout(boolean hasType, List<Feature> l, int select, int totalNames)
  {
    if (currentAtMinIndent() == Token.t_lbrace ||
        currentAtMinIndent() == Token.t_is     ||
        isOperator(true, "=>"))
      {
        if (select != FuzionConstants.NO_SELECT)
          {
            AstErrors.destructuringNonFields(tokenSourcePos(), null);
          }

        return implRout(hasType);
      }
    else if (isOperator(true, ":="))
      {
        return implFldInit(hasType, l, select, totalNames);
      }
    else
      {
        syntaxError(tokenPos(), "'is', ':=' or '{'", "impl");
        return Impl.FIELD;
      }
  }


  /**
   * Parse implFldInit
   *
implFldInit : ":=" operatorExpr      // may start at min indent
            ;
   */
  Impl implFldInit(boolean hasType, List<Feature> l, int select, int totalNames)
  {
    SourcePosition pos = tokenSourcePos();
    Impl result;
    if (!skip(true, ":="))
      {
        syntaxError(tokenPos(), "':='", "implFldInit");
      }

    if (select == FuzionConstants.NO_SELECT)
      {
        result = new Impl(pos,
                          operatorExpr(), // block()?
                          hasType ? Impl.Kind.FieldInit
                                  : Impl.Kind.FieldDef);
      }
    else
      {
        if (CHECKS) check
          (l != null, totalNames > 0);

        if (l.size() == 0)
          {
            l.add(Feature.destructure(pos, operatorExpr()));
          }

        var tmpName = l.getFirst().baseName();
        var s = new Select(pos, null, tmpName, select, true, totalNames);
        result = new Impl(pos,
                          s,
                          hasType ? Impl.Kind.FieldInit
                                  : Impl.Kind.FieldDef);
      }
    return result;
  }


  /**
   * Check if the current position starts an impl.  Does not change the position
   * of the parser.
   *
   * @return true iff the next token(s) start an impl.
   */
  boolean isImplPrefix()
  {
    return
      currentAtMinIndent() == Token.t_lbrace ||
      currentAtMinIndent() == Token.t_is ||
      isOperator(true, ":=") ||
      isOperator(true, "=>");
  }


  /**
   * Parse type
   *
type        : boundType
            | freeType
            ;
freeType    : name ":" type
            ;
   */
  UnresolvedType type()
  {
    boolean isName = isNamePrefix();
    UnresolvedType result = boundType();
    if (isName &&
        result.mayBeFreeType() &&
        skipColon())
      {
        result = new FreeType(result.pos(), result.freeTypeName(), type());
      }
    return result;
  }


  /**
   * Parse boundType
   *
boundType   : onetype ( PIPE onetype ) *
            ;
   */
  UnresolvedType boundType()
  {
    var result = onetype();
    if (isOperator('|'))
      {
        List<AbstractType> l = new List<>(result);
        while (skip('|'))
          {
            l.add(onetype());
          }
        result = new ParsedType(result.pos(), FuzionConstants.CHOICE_NAME, l);
      }
    return result;
  }


  /**
   * Check if the current position starts a type.  Does not change the position
   * of the parser.
   *
   * @return true iff the next token(s) starts a type.
   */
  boolean isTypePrefix()
  {
    switch (current())
      {
      case t_lparen: return true;
      case t_universe: return true;
      default: return isNamePrefix();
      }
  }


  /**
   * Check if the current position is a type.  Does not change the position
   * of the parser.
   *
   * @return true iff the next token(s) form a type.
   */
  boolean isType()
  {
    return fork().skipType();
  }


  /**
   * Check if the current position can be parsed as a type and skip it if this is the case.
   *
   * @return true iff a type was found and skipped, otherwise no type was found
   * and the parser/lexer is at an undefined position.
   */
  boolean skipType()
  {
    return skipType(false, true);
  }


  /**
   * Check if the current position can be parsed as a type and skip it if this is the case.
   *
   * @param isFunctionReturnType true if this is a function return type. In this
   * case, a function type {@code (a,b)->c} may not be split into a new line after
   * {@code ->}.
   *
   * @param allowTypeInParentheses true iff the type may be surrounded by
   * parentheses, i.e., '(i32, list bool)', '(stack f64)', '()'.
   *
   * @return true iff a type was found and skipped, otherwise no type was found
   * and the parser/lexer is at an undefined position.
   */
  boolean skipType(boolean isFunctionReturnType,
                   boolean allowTypeInParentheses)
  { // we forbid tuples like '(a,b)', '(a)', '()', but we allow lambdas '(a,b)->c' and choice
    // types '(a,b) | (d,e)'

    var hasForbiddenParentheses = !allowTypeInParentheses && !fork().skipOneType(isFunctionReturnType,
                                                                                     false);
    var res = skipOneType(isFunctionReturnType, true);
    while (res && skip('|'))
      {
        res = skipOneType(isFunctionReturnType, true);
        hasForbiddenParentheses = false;
      }
    skip("...");
    return res && !hasForbiddenParentheses && (!skipColon() || skipType());
  }


  /**
   * Parse onetype
   *
onetype     : simpletype "->" simpletype    // if used as function return type, no line break allowed after {@code ->}
            | pTypeList  "->" simpletype    // if used as function return type, no line break allowed after {@code ->}
            | pTypeList
            | LPAREN type RPAREN typeTail
            | simpletype
            ;
pTypeList   : LPAREN typeList RPAREN
            ;
pTypeListOpt: pTypeList
            |
            ;
typeOpt     : type
            |
            ;
   */
  UnresolvedType onetype()
  {
    UnresolvedType result;
    SourcePosition pos = tokenSourcePos();
    if (current() == Token.t_lparen)
      {
        var a = bracketTermWithNLs(PARENS, "pTypeList", () -> current() != Token.t_rparen ? typeList() : UnresolvedType.NONE);
        if (splitSkip("->"))
          {
            result = UnresolvedType.funType(pos, type(), a);
          }
        else if (a.size() == 1)
          {
            result = typeTail((UnresolvedType) a.getFirst());
          }
        else
          {
            result = new ParsedTupleType(pos, a);
          }
      }
    else
      {
        result = simpletype(null);
        if (splitSkip("->"))
          {
            result = UnresolvedType.funType(pos, type(), new List<>(result));
          }
      }
    return result;
  }


  /**
   * Check if the current position starts a onetype and skip it.
   *
   * @param isFunctionReturnType true if this is a function return type. In this
   * case, a function type {@code (a,b)->c} may not be split into a new line after
   * {@code ->}.
   *
   * @param allowTypeInParentheses true iff the type may be surrounded by
   * parentheses, i.e., '(i32, list bool)', '(stack f64)', '()'.
   *
   * @return true iff the next token(s) is a onetype, otherwise no onetype was
   * found and the parser/lexer is at an undefined position.
   */
  boolean skipOneType(boolean isFunctionReturnType,
                      boolean allowTypeInParentheses)
  {
    boolean result;
    var f = fork();
    if (f.skipBracketTermWithNLs(PARENS, () -> f.current() == Token.t_rparen || f.skipTypeList()))
      {
        result = skipBracketTermWithNLs(PARENS, () -> current() == Token.t_rparen || skipTypeList());
        var p = tokenPos();
        var l = line();
        if (splitSkip("->"))
          {
            result = (!isFunctionReturnType || l == line()) && skipType();
          }
        else
          {
            result = result && skipTypeTail();
          }
        result = result && (allowTypeInParentheses || p < tokenPos());
      }
    else
      {
        result = skipSimpletype();
        var l = line();
        if (result && splitSkip("->"))
          {
            result =
              (!isFunctionReturnType || l == line()) &&
              skipType();
          }
      }
    return result;
  }


  /**
   * Parse simpletype
   *
   * @param lhs the left hand side for this type that was already parsed, null
   * if none.
   *
simpletype  : name typePars typeTail
            ;
   */
  UnresolvedType simpletype(UnresolvedType lhs)
  {
    if (lhs == null && current() == Token.t_universe)
      {
        lhs = universe().asParsedType();
      }
    else
      {
        var n = name();
        var a = typePars();
        lhs = new ParsedType(n._pos, n._name, a, lhs);
      }
    return typeTail(lhs);
  }


  /**
   * Check if the current position is a simpletype and skip it.
   *
   * @return true iff the next token(s) is a simpletype, otherwise no simpletype
   * was found and the parser/lexer is at an undefined position.
   */
  boolean skipSimpletype()
  {
    return (skip(Token.t_universe) || skipName() && skipTypePars()) &&
      skipTypeTail();
  }


  /**
   * Parse typeTail
   *
   * @param lhs the left hand side for this type that was already parsed, null
   * if none.
   *
typeTail    : dot simpletype
            | dot "this" typeTail
            |
            ;
   */
  UnresolvedType typeTail(UnresolvedType lhs)
  {
    var result = lhs;
    if (skipDot())
      {
        if (skip(Token.t_this))
          {
            var qn = lhs.asQualifier();
            if (qn == null)
              {
                AstErrors.qualifierExpectedForDotThis(lhs);
                result = new ParsedType(tokenSourcePos(), Errors.ERROR_STRING);
              }
            else
              {
                result = typeTail(new QualThisType(sourceRange(lhs.pos()), qn));
              }
          }
        else
          {
            result = simpletype(lhs);
          }
      }
    return result;
  }


  /**
   * Check if the current position is a typeTail and skip it.
   *
   * @return true iff the next token(s) is a typeTail, otherwise no typeTail
   * was found and the parser/lexer is at an undefined position.
   */
  boolean skipTypeTail()
  {
    return
      !skipDot() || skip(Token.t_this) && (!skipDot() || skipSimpletype()) || skipSimpletype();
  }


  /**
   * Parse typePars
   *
typePars    : typeInParens typePars
            | "(" typeList ")"
            |
            ;
   */
  List<AbstractType> typePars()
  {
    if (ignoredTokenBefore() || current() != Token.t_lparen)
      {
        var res = new List<AbstractType>();
        while (isTypePrefix())
          {
            res.add(typeInParens());
          }
        return res;
      }
    else
      {
        return bracketTermWithNLs(PARENS, "typePars",
                                  () -> typeList(),
                                  () -> new List<>());
      }
  }


  /**
   * Parse typeInParens
   *
   * This is a little tricky since a lambda '()->i32' or '(u8,bool)->f64' is a type,
   * while '(u8)', '((()->i32))' or '((((u8,bool)->f64)))' are types in parentheses.
   *
typeInParens: "(" typeInParens ")"
            | type         // no white space unless enclosed in { }, [ ], or ( ).
            ;
   */
  AbstractType typeInParens()
  {
    AbstractType result;
    if (current() == Token.t_lparen)
      {
        var pos = tokenPos();
        var l = bracketTermWithNLs(PARENS, "typeInParens",
                                   () -> typeList(),
                                   () -> new List<AbstractType>());
        var eas = endAtSpaceOrSemi(tokenPos());
        if (!ignoredTokenBefore() && splitSkip("->"))
          {
            result = UnresolvedType.funType(sourcePos(pos), type(), l);
          }
        else if (l.size() == 1)
          {
            result = l.get(0);
            if (!ignoredTokenBefore())
              {
                result = typeTail((UnresolvedType) result);
              }
          }
        else
          {
            result = new ParsedType(sourcePos(pos), "tuple", l);
          }
        endAtSpaceOrSemi(eas);
      }
    else
      {
        var eas = endAtSpaceOrSemi(tokenPos());
        result = type();
        endAtSpaceOrSemi(eas);
      }
    return result;
  }


  /**
   * Check if the current position has typePars and skip them.
   *
   * @return true iff the next token(s) form typePars, otherwise no typePars
   * was found and the parser/lexer is at an undefined position.
   */
  boolean skipTypePars()
  {
    if (ignoredTokenBefore() || current() != Token.t_lparen)
      {
        while (skipTypeInParens())
          {
          }
        return true;
      }
    else
      {
        var f = fork();
        if (f.skipBracketTermWithNLs(PARENS, ()->f.skipTypeList()))
          {
            skipBracketTermWithNLs(PARENS, ()->skipTypeList());
            return true;
          }
      }
    return false;
  }


  /**
   * Check if the current position has typeInParens and skip them.
   *
   * @return true if a typeInParens was skipped
   */
  boolean skipTypeInParens()
  {
    if (isTypePrefix())
      {
        var f = fork();
        f.endAtSpaceOrSemi(tokenPos());
        if (f.skipType())
          {
            var eas = endAtSpaceOrSemi(tokenPos());
            skipType();
            endAtSpaceOrSemi(eas);
            return true;
          }
      }
    var f = fork();
    if (f.skipBracketTermWithNLs(PARENS, ()->f.skipTypeList()))
      {
        return skipBracketTermWithNLs(PARENS, ()->skipTypeList());
      }
    return false;
  }


  /**
   * Check if the current position is a type followed by Token next and, if op
   * != null, operator op.  If this is the case, skip it.
   *
   * @return true iff the next token(s) form type followed by next/op, otherwise
   * no type followed by next/op was found and the parser/lexer is at an
   * undefined position.
   */
  boolean skipTypeFollowedBy(Token next, String op)
  {
    return
      skipType() &&
      (next == Token.t_op || skip(next)) &&
      (next != Token.t_op || skip(op));
  }


  /**
   * Check if the current position is a type followed by '=>'.  If this is the
   * case, skip it.
   *
   * @return true iff the next token(s) form type followed by '=>', otherwise no
   * type followed by '=>' was found and the parser/lexer is at an undefined
   * position.
   */
  boolean skipTypeFollowedByArrow()
  {
    return skipTypeFollowedBy(Token.t_op, "=>");
  }


  /**
   * Check if the current position is a type followed by {.  Does not change the
   * position of the parser.
   *
   * @return true iff the next token(s) is a type followed by '{', otherwise no
   * type followed by '{' was found and the parser/lexer is at an undefined
   * position.
   */
  boolean isTypeFollowedByLBrace()
  {
    return fork().skipTypeFollowedBy(Token.t_lbrace, null);
  }


  /**
   * Check if the current position is a type followed by :.  Does not change the
   * position of the parser.
   *
   * @return true iff the next token(s) is a type followed by ':, otherwise no
   * type followed by ':' was found and the parser/lexer is at an undefined
   * position.
   */
  boolean isTypeFollowedByColon()
  {
    return fork().skipTypeFollowedBy(Token.t_op, ":");
  }


  /**
   * Parse comma if it is found
   *
comma       : COMMA
            ;
   *
   * @return true iff a comma was found and skipped.
   */
  boolean skipComma()
  {
    return skip(Token.t_comma);
  }


  /**
   * Parse colon if it is found
   *
colon       : ":"
            ;
   *
   * @return true iff a colon was found and skipped.
   */
  boolean skipColon()
  {
    return skip(':');
  }


  /**
   * Parse dot.
   *
dot         : PERIOD   // may appear in new line even if parsed as part of exprInLine
            ;
   */
  void dot()
  {
    if (!skipDot())
      {
        syntaxError(Token.t_period.toString(), "dot");
      }
  }


  /**
   * Parse "." if it is found.
   *
   * @return true iff a "." was found and skipped.
   */
  boolean skipDot()
  {
    var result = skip(Token.t_period);
    if (!result)
      { // allow dot to appear in new line
        var oldLine = sameLine(-1);
        result = skip(Token.t_period);
        sameLine(result ? line() : oldLine);
      }
    return result;
  }


  /**
   * Check if current is ".".
   */
  boolean isDot()
  {
    var oldLine = sameLine(-1);
    var result = current() == Token.t_period;
    sameLine(oldLine);
    return result;
  }

}

/* end of file */
