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
 * Source of class Loop
 *
 *---------------------------------------------------------------------*/

package dev.flang.ast;

import java.util.Set;
import java.util.TreeSet;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import dev.flang.util.ANY;
import dev.flang.util.FuzionConstants;
import dev.flang.util.FuzionOptions;
import dev.flang.util.List;
import dev.flang.util.Pair;
import dev.flang.util.SourcePosition;
import dev.flang.util.SourceRange;


/**
 * Loops are very generic in Fuzion.  The basic loop structure consists of a
 * list of index variables, a loop failure condition, a loop body, a loop
 * success condition and a loop epilog consisting of a branch executed after
 * successful loop termination and one after failed loop termination.
 *
 * In general, this is
 * <pre>{@code

for
  x1 := init1, next1
  x2 in set2
  x3 := init3, next3
  x4 in set4
  x5 := init5, next5
while <whileCond>
  <body>
until <untilCond>
  <success>
else
  <failure>

 * }</pre>This will be converted into a loop prolog that defines a variable to hold the
 * loop success, defines temp vars for streams as needed and initializes the
 * index variables
 * <pre>{@code

// loop prolog
x1 := init1
list2 := set2.as_list
### loopElse will be put here ###
match list2
  c2 Cons =>
    x2 := c2.head
    x2t := c2.tail
    x3 := init3
    list4 := set4.as_list
    match list4
      c4 Cons =>
        x4 := c4.head
        x4t := c4.tail
        x5 := init5

        ### loop will be put here ###

      _ nil => loopElse
  _ nil => loopElse

 * }</pre>
 * The loop will be implemented using a tail recursive feature as follows
 * <pre>{@code

loop(x1, x2, x2a, x3, x4, x4a, x5, ... inferred-type) =>
    if whileCond
      <body>
      if untilCond
        <success>
        ### OPTIONAL TRUE ###
      else ### nextIteration will be put here ###
        loop(x1,x2,x2t,x3,x4,x4t,x5,...)   // tail recursion
      else
        <failure>
    else
      <failure>
loop(x1,x2,x2t,x3,x4,x4t,x5,...)

 *}</pre>
 * The part marked
 *
 *   ### nextIteration will be put here ###
 *
 * is code that calculates the next values of the index variables similar
 * to the prolog
 * <pre>{@code

// nextIteration:
x1 := next1
### loopElse will be put here ###
match x2a
  c2 Cons =>
    x2 := c2.head
    x2t := c2.tail
    x3 := next3
    match x4a
      c4 Cons =>
        x4 := c4.head
        x4t := c4.tail
        x5 := next5

        ### loop tail recursive call will be put here ###

      _ nil => loopElse
  _ nil => loopElse

 * }</pre>
 * If needed, the code for the {@code <failure>} case will be put into a loopElse
 * feature that can be called at different locations:
 * <pre>{@code

loopElse() =>
  <failure>
  ### OPTIONAL FALSE ###

 * }</pre>
 * In case {@code <success>} or {@code <failure>} are missing or do (syntactically) not produce
 * a result, an automatic result {@code TRUE} or {@code FALSE}, resp., will be added.
 *
 * @author Fridtjof Siebert (siebert@tokiwa.software)
 */
public class Loop extends ANY
{

  /*-------------------------  static variables -------------------------*/


  /**
   * quick-and-dirty way to make unique names for loop result vars
   */
  static private long _id_ = 0;

  /**
   * quick-and-dirty way to make unique names for loop variants
   */
  static private long _id_var_ = 0;


  /**
   * env var to enable debug output for code generated for loops:
   *
   * To enable, use fz with:
   *
   *   dev_flang_ast_FUZION_DEBUG_LOOPS=true
   */
  static private final boolean FUZION_DEBUG_LOOPS = FuzionOptions.boolPropertyOrEnv("dev.flang.ast.FUZION_DEBUG_LOOPS");


  /*----------------------------  constants  ----------------------------*/


  /**
   * The list of index variables of this loop, never null
   */
  private final List<Feature> _indexVars;


  /**
   * The list of next values for index variables, may contain null for index
   * variables that do not get update
   */
  private final List<Feature> _nextValues;


  /**
   * The block containing the implementation of the loop.
   */
  private final Block _impl;


  /**
   * The name of this loop's tail recursive routine, used as prefix for internal names
   */
  private final String _rawLoopName;


  /**
   * Position of the "else" keyword if present, or something close to it if not
   */
  private final SourcePosition _elsePos;


  /**
   * the sourceposition position of the loop
   */
  private final SourcePosition _pos;


  /**
   * Success block or null.
   */
  private final Block _successBlock;


  /**
   * Else block or null if not present. Parsed three times since we might need the code three times.
   */
  private final Expr _elseBlock;


  /*----------------------------  variables  ----------------------------*/


  /**
   * In case the else-clause has to be put into a routine, these are two
   * routines, the first for the prolog, the other for the rest of the loop.
   */
  private Feature[] _loopElse;


  /**
   * Has there been an error found in the loops code?
   * This is used for displaying/suppressing loop specific error messages.
   */
  private boolean _defunct = false;


  /*--------------------------  constructors  ---------------------------*/


  /**
   * Constructor for a loop
   *
   * @param pos Position of the initial keyword ("for", "variant", "while")
   * introducing this loop.
   *
   * @param iv index vars of this loop
   *
   * @param nv next values for index variables
   *
   * @param variant loop variant or null
   *
   * @param inv loop invariant or null
   *
   * @param whileCond loop while condition or null for true.
   *
   * @param block loop body or null for empty loop
   *
   * @param untilCond condition to exit loop successfully, null for false.
   *
   * @param sb block to execute on successful loop exit, null for none.
   *
   * @param eb0 block to execute on unsuccessful loop exit, null for none.
   */
  public Loop(SourcePosition pos,
              List<Feature> iv,
              List<Feature> nv,
              Expr variant,
              List<Cond> inv,
              Expr whileCond,
              Block block,
              Expr untilCond,
              Block sb,
              SourcePosition ePos,
              Expr eb0,
              Expr eb1,
              Expr eb2)
  {
    if (PRECONDITIONS) require
      (iv != null && iv.stream().allMatch(x -> x != null),
       nv != null && nv.stream().allMatch(x -> x != null),
       iv.size() == nv.size(),
       sb == null || untilCond != null,
       eb0 == null || eb0 instanceof Block || eb0 instanceof Match);

    _pos       = pos;
    _elsePos   = ePos;
    _indexVars = iv;
    _nextValues = nv;
    block = Block.newIfNull(block);
    _successBlock = sb;
    var loopName = FuzionConstants.REC_LOOP_PREFIX +  _id_++ ;
    _rawLoopName = loopName;
    var iterates = iterates();
    if (!iterates && whileCond == null && eb0 != null)
      {
        AstErrors.loopElseBlockRequiresWhileOrIterator(pos, eb0);
      }

    // if there are no iterates then else block may access every loop var.
    // if there are iterates we move else block to feature and
    // insert it later, see `addIterators()`.
    if (eb0 != null && iterates)
      {
        moveElseBlockToRoutine(eb0, eb1, eb2);
      }
    _elseBlock = eb0 != null && iterates
      ? new Block(new List<>(_loopElse[1], callLoopElse(1)))
      : eb0;

    var prologBlock = new List<Expr>();
    var nextItBlock = new List<Expr>();

    var r = addIterators(prologBlock, nextItBlock);
    var prologSuccessBlock = r.v0();
    var nextItSuccessBlock = r.v1();

    var formalArguments = new List<AbstractFeature>();
    var initialActuals = new List<Expr>();
    var nextActuals = new List<Expr>();
    initialArguments(formalArguments, initialActuals, nextActuals);

    var tailRecursiveCall = new Call(pos, null, loopName, nextActuals);
    nextItSuccessBlock.add(tailRecursiveCall);

    Expr nextIteration = untilCond == null
      ? new Block(nextItBlock)
      : Match.createIf(untilCond.pos(),
               untilCond,
               _successBlock == null || _successBlock._expressions.isEmpty()
                 ? new Block() { public SourcePosition pos() { return new SourceRange(pos._sourceFile, pos.bytePos(), _elsePos.byteEndPos()); }; }
                 : Block.fromExpr(_successBlock),
               new Block(nextItBlock), AbstractMatch.Kind.Until);

    block._expressions.add(nextIteration);
    if (whileCond != null)
      {
        block = Block.fromExpr(Match.createIf(whileCond.pos(), whileCond, block, _elseBlock, AbstractMatch.Kind.While));
      }
    if (inv != null)
      {
        block = new Block(new List<>(Contract.asFault(inv, "invariantcondition_fault"), block));
      }
    if (variant != null)
      {
        var i64one = new ParsedCall(new ParsedCall(Universe.instance, new ParsedName(SourcePosition.builtIn, "i64")), new ParsedName(SourcePosition.builtIn, "one"));
        var i64minusOne = new ParsedOperatorCall(i64one, new ParsedName(SourcePosition.builtIn, FuzionConstants.PREFIX_OPERATOR_PREFIX + "-"), 10);

        // wrap variant expression to add type check for later phase
        // loop variant must be of type i64
        var var0 = new Expr() {
          Expr v0 = variant;

          // should the variant expression be unwrapped again (after type was checked once)
          boolean replace = false;

          @Override
          public SourcePosition pos()
          {
            return v0.pos();
          }

          @Override
          protected Expr visit(FeatureVisitor v, AbstractFeature outer)
          {
            v0 = v0.visit(v, outer);
            return replace ? v0 : this;
          }

          @Override
          Expr propagateExpectedType(Resolution res, Context context, AbstractType t, Supplier<String> from)
          {
            v0 = v0.propagateExpectedType(res, context, t, from);
            return this;
          }

          @Override
          AbstractType typeForInferencing()
          {
            var result = v0.typeForInferencing();
            if (result != null && result != Types.t_ERROR && result.compareTo(Types.resolved.t_i64) != 0)
              {
                AstErrors.wrongLoopVariantType(variant);
                result = Types.t_ERROR;
              }
            return result;
          }

          @Override
          public AbstractType type()
          {
            // type was checked, so variant can be unwrapped again
            replace = true;

            var result = v0.type();
            if (result != Types.t_ERROR && result.compareTo(Types.resolved.t_i64) != 0)
              {
                AstErrors.wrongLoopVariantType(variant);
                result = Types.t_ERROR;
              }
            return result;
          }
        };

        // variant is internally reduced by one so initially value is guaranteed to be smaller than i64.max, therefore check for variant >= -1
        var var1 = new ParsedOperatorCall(var0,  new ParsedName(var0.sourceRange(), FuzionConstants.INFIX_RIGHT_OR_LEFT_OPERATOR_PREFIX + "-^"),  5, i64one);

        // current value of loop variant
        var varFn = new ParsedName(SourcePosition.builtIn, "#variantExp" + _id_var_++);
        var f = new Feature(SourcePosition.builtIn,
                  Visi.PRIV,
                  0,
                  new ParsedType(SourcePosition.builtIn, "i64"),
                  varFn._name,
                  Contract.EMPTY_CONTRACT,
                  Impl.FIELD);
        var varAss = new Assign(SourcePosition.builtIn, varFn , var1);
        var varCurVal = new ParsedCall(varFn);

        // previous value of loop variant
        var varPrevValName = "#var_prev_value" + _id_var_++;
        var varPrevVal = new ParsedCall(new ParsedName(SourcePosition.builtIn, varPrevValName));

        // condition that variant must be non negative
        // because variant is internally decremented by one, check is made for `>= -1` instead of `>= 0`
        var varNonNegative    = new ParsedOperatorCall(varCurVal,  new ParsedName(SourcePosition.builtIn, FuzionConstants.INFIX_RIGHT_OR_LEFT_OPERATOR_PREFIX + ">="),  5, i64minusOne);

        // condition that variant must decrease in each iteration
        var varDecreasing     = new ParsedOperatorCall(varCurVal,  new ParsedName(SourcePosition.builtIn, FuzionConstants.INFIX_RIGHT_OR_LEFT_OPERATOR_PREFIX + "<"),   5, varPrevVal);

        // combine variant conditions
        var variantCondition  = new ParsedOperatorCall(varNonNegative, new ParsedName(variant.sourceRange(),  FuzionConstants.INFIX_RIGHT_OR_LEFT_OPERATOR_PREFIX + "&&"),  4, varDecreasing);

        // add definition and assignment of current variant value as well as check for variant conditions
        block = new Block(new List<>(f, varAss, asVarFault(variantCondition), block));

        // add formal argument for variant value
        formalArguments.add(
          new Feature(SourcePosition.builtIn,
                  Visi.PRIV,
                  0,
                  new ParsedType(SourcePosition.builtIn, "i64"),
                  varPrevValName,
                  Contract.EMPTY_CONTRACT,
                  Impl.FIELD)
        );

        // initial value for previous variant is set to i64.max, therefore variant defined by user is internally decremented by one
        initialActuals.add(new ParsedCall(new ParsedCall(Universe.instance, new ParsedName(SourcePosition.builtIn, "i64")), new ParsedName(SourcePosition.builtIn, "max")));

        // add current variant value
        nextActuals.add(varCurVal);
      }
    var p = block.pos();
    Feature loop = new Feature(p,
                               Visi.PRIV,
                               0,
                               NoType.INSTANCE,
                               new List<String>(loopName),
                               formalArguments,
                               AbstractCall.NO_CALLS,
                               Contract.EMPTY_CONTRACT,
                               new Impl(p, block, Impl.Kind.RoutineDef))
      {
        @Override public void setOuter(AbstractFeature outer) {
          propagateResultType(outer);
          super.setOuter(outer);
        }

        /**
         * if loop is the result of outer feature
         * and outer has an explicit result type
         * propagate this result type to the loop.
         * @param outer
         */
        private void propagateResultType(AbstractFeature outer)
        {
          var setExplicitResultType =
             ((Block)outer.code()).resultExpression() == _impl;
          if (((Feature)outer).returnType() instanceof FunctionReturnType frt && setExplicitResultType)
            {
              if (Loop.this.producesResult())
                {
                  setFunctionReturnType(frt.functionReturnType());
                }
              if (_loopElse != null)
                {
                  for (int i = 0; i < _loopElse.length; i++)
                    {
                      _loopElse[i].setFunctionReturnType(frt.functionReturnType());
                    }
                }
            }
        }
      };

    var initialCall = new Call(pos, null, loopName, initialActuals);
    prologSuccessBlock.add(initialCall);

    _impl           = new Block(true, new List<>(loop, prologBlock));
  }


  /*-----------------------------  methods  -----------------------------*/


  /**
   * Return the AST for this loop using a tail recursive call.
   */
  public Expr tailRecursiveLoop()
  {
    if (FUZION_DEBUG_LOOPS)
      {
        say(_impl);
      }
    return _impl;
  }


  /**
   * Does this loop potentially yield a result?
   * @return
   */
  private boolean producesResult()
  {
    return (_successBlock != null && !_successBlock._expressions.isEmpty()) || _elseBlock != null;
  }


  /**
   * Creates code for the given loop variant expression
   *
   * @param variantExpr the loop variant expression
   */
  Expr asVarFault(Expr variantExpr)
  {
    var p = variantExpr.sourceRange();
    var f = new Call(p, "fuzion");
    var r = new Call(p, f, "runtime");
    var e = new Call(p, r, "variantcondition_fault", new List<>(new StrConst(p, p.sourceText())));
    return Match.createIf(p, variantExpr, new Block(), e, AbstractMatch.Kind.Contract);
  }


  /**
   * Is any of the _indexVars an iteration ('x in Set')?
   */
  private boolean iterates()
  {
    var result = false;
    for (var f : _indexVars)
      {
        result = result || f.impl()._kind == Impl.Kind.FieldIter;
      }
    return result;
  }


  /**
   * Create code that moves the else block into dedicated routines.
   */
  private void moveElseBlockToRoutine(Expr eb0, Expr eb1, Expr eb2)
  {
    _loopElse = new Feature[3];
    for (int ei=0; ei<3; ei++)
      {
        var name = _rawLoopName + "else" + ei;
        _loopElse[ei] = new Feature(_elsePos,
                                    Visi.PRIV,
                                    0,
                                    NoType.INSTANCE,
                                    new List<String>(name),
                                    new List<>(),
                                    AbstractCall.NO_CALLS,
                                    Contract.EMPTY_CONTRACT,
                                    new Impl(_elsePos, ei == 0 ? eb0 : (ei == 1 ? eb1 : eb2), Impl.Kind.RoutineDef));
      }
  }


  /**
   * Create a call to the feature that contains the else block of this loop.
   *
   * @param elseNum
   * 0 for a call to else-clause in the loop prolog
   * 1 for a call to else-clause if while-condition fails
   * 2 for a call to else-clause in remaining cases
   *
   * @return an expression that performs the call
   */
  private Expr callLoopElse(int elseNum)
  {
    if (PRECONDITIONS) require
                         (_loopElse != null);

    return new Call(_elsePos,
                    _loopElse[elseNum].baseName());
  }


   /**
   * Create an actual argument that passes the value of an index var to the tail
   * recursive loop feature.
   *
   * The source position and range are taken from the expression that defines
   * the value such that error messages, e.g., for failed type inference, refer
   * to that expression and not to the index variable's name.
   *
   * @param f an index var (for the initial value) or the corresponding feature
   * from _nextValues (for the value used in the next iteration)
   *
   * @param prefix ITER_ARG_PREFIX_INIT or ITER_ARG_PREFIX_NEXT
   *
   * @param name the base name of the index var
   *
   * @param fallback the position to be used in case the value of f does not
   * correspond to an expression in the source code, e.g., for an iterating
   * index var ('for x in s') whose Impl was replaced in addIterators.
   */
  private Call iterArgActual(Feature f, String prefix, String name, SourcePosition fallback)
  {
    var e = f.impl().expr();
    var useE = e != null && !e.pos().isBuiltIn();
    var result = new Call(useE ? e.pos() : fallback, prefix + name);
    // NYI: CLEANUP: set source range/pos in constructor call
    if (useE && e.sourceRange() instanceof SourceRange r)
      {
        result.setSourceRange(r);
      }
    return result;
  }


  /**
   * Helper routine to determine the formal and actual arguments to be passed to the tail recursive loop
   *
   * @param formalArguments will receive the formal argument declarations
   *
   * @param initialActuals will receive the initial actual arguments after prolog
   *
   * @param nextActuals will receive the actual arguments after nextIteration
   */
  private void initialArguments(List<AbstractFeature> formalArguments,
                                List<Expr> initialActuals,
                                List<Expr> nextActuals)
  {
    int iteratorCount = 0;
    var ivi = _indexVars .iterator();
    var nvi = _nextValues.iterator();

    while (ivi.hasNext())
      {
        Feature f = ivi.next();
        Feature n = nvi.next();

        // iterators should have been replaced by FieldDef in `addIterators`
        if (CHECKS) check
          (f.impl()._kind != Impl.Kind.FieldIter);

        var p = f.pos();
        var ia = iterArgActual(f                 , FuzionConstants.ITER_ARG_PREFIX_INIT, f.baseName(), p);
        var na = iterArgActual(n                 , FuzionConstants.ITER_ARG_PREFIX_NEXT, f.baseName(), p);
        var type = (f.impl()._kind == Impl.Kind.FieldDef)
          ? null        // index var with type inference from initial actual
          : f.returnType().functionReturnType();
        var arg = new Feature(p,
                              Visi.PRIV,
                              type,
                              f.baseName(),
                              type != null ? Impl.FIELD
                                           : new Impl(Impl.Kind.FieldActual));
        arg._isIndexVarUpdatedByLoop = true;
        // no need to add for features named just underscore: _
        if (!f.featureName().isInternal())
          {
            formalArguments.add(arg);
            initialActuals .add(ia);
            nextActuals    .add(na);
          }
        if (f._isLoopIterator)
          {
            var argList = new Feature(SourcePosition.notAvailable,
                                      Visi.PRIV,
                                      null,
                                      f._loopIteratorListName + "arg",
                                      new Impl(Impl.Kind.FieldActual));
            formalArguments.add(argList);
            var listName = _rawLoopName + "list" + (iteratorCount++);
            initialActuals.add(new Call(p, new Call(p, listName + "cons"), "tail"));
            nextActuals.add(new Call(p, new Call(p, listName + "cons"), "tail"));
          }
      }
  }


  /*
   * Get a FeatureVisitor that prefixes calls that are contained
   * in set names with the given prefix.
   */
  private FeatureVisitor prefixVisitor(Set<String> names, String prefix)
  {
    return new FeatureVisitor() {
      @Override
      public Expr action(Call c)
      {
        if (c._target == null && names.contains(c._name))
          {
            c._name = prefix + c._name;
          }
        return super.action(c);
      }

      @Override
      public Expr action(Function f)
      {
        // we must not replace calls to the lambda args
        // this will raise ambiguity errors later
        var n = new TreeSet<>(names);
        n.removeAll(f._names.stream().map(x -> x._name).collect(Collectors.toSet()));
        f.expr().visit(prefixVisitor(n, prefix), null);
        return super.action(f);
      }

      @Override
      public Expr action(Feature f, AbstractFeature outer)
      {
        var expr = f.impl().expr();
        if (expr != null)
          {
            // we must not replace calls to the
            // feature itself or any of its args
            // this will raise ambiguity errors later
            var n = new TreeSet<>(names);
            n.remove(f.baseName());
            for (var arg : f.arguments())
              {
                n.remove(arg.baseName());
              }
            expr.visit(prefixVisitor(n, prefix), f);
          }
        return super.action(f, outer);
      }
    };
  }


  /**
   * Helper routine to add code to prologBlock and nextItBlock for index vars,
   * and return the corresponding success blocks.
   */
  private Pair<List<Expr>,List<Expr>> addIterators(List<Expr> prologBlock, List<Expr> nextItBlock)
  {
    boolean mustDeclareLoopElse = _loopElse != null;
    int iteratorCount = 0;
    var ivi = _indexVars .iterator();
    var nvi = _nextValues.iterator();

    var names = new TreeSet<String>();

    while (ivi.hasNext())
      {
        Feature f = ivi.next();
        Feature n = nvi.next();

        f.impl().expr().visit(prefixVisitor(names, FuzionConstants.ITER_ARG_PREFIX_INIT), null);
        n.impl().expr().visit(prefixVisitor(names, FuzionConstants.ITER_ARG_PREFIX_NEXT), null);

        if (f.impl()._kind == Impl.Kind.FieldIter)
          {
            if (mustDeclareLoopElse)
              { // we declare loopElse function after all non-iterating index
                // vars such that the else clause can access these vars.
                prologBlock.add(_loopElse[0]);
                nextItBlock.add(_loopElse[2]);
                mustDeclareLoopElse = false;
              }
            var listName = _rawLoopName + "list" + (iteratorCount++);
            var p = SourcePosition.notAvailable;
            Call asList = new Call(f.impl().expr().pos(), f.impl().expr(), "as_list");
            Feature list = new Feature(p,
                                         Visi.PRIV,
                                         /* modifiers */   0,
                                         /* return type */ NoType.INSTANCE,
                                         /* name */        new List<>(listName),
                                         /* args */        new List<>(),
                                         /* inherits */    new List<>(),
                                         /* contract */    null,
                                         /* impl */        new Impl(p, asList, Impl.Kind.FieldDef));
            list._isIndexVarUpdatedByLoop = true;  // hack to prevent error AstErrors.initialValueNotAllowed(this)
            prologBlock.add(list);
            ParsedType nilType = new ParsedType(p, "nil");
            ParsedType consType = new ParsedType(p, "Cons");
            Call next1    = new Call(p, new Call(p, listName + "cons"), "head");
            Call next2    = new Call(p, new Call(p, listName + "cons"), "head");
            List<Expr> prolog2 = new List<>();
            List<Expr> nextIt2 = new List<>();
            Case match1c = new Case(p, consType, listName + "cons", new Block(prolog2));
            Case match1n = new Case(p, nilType, listName + "nil", (_loopElse != null) ? Block.fromExpr(callLoopElse(0)) : Block.newIfNull(null));
            Match match1 = new Match(p, new Call(p, listName), new List<AbstractCase>(match1c, match1n))
            {
              @Override
              void showIncomptiableTypesError()
              {
                _defunct = true;
                AstErrors.loopResultsInTwoIncompatibleTypes(_pos, this);
              }
            };
            Case match2c = new Case(p, consType, listName + "cons", new Block(nextIt2));
            Case match2n = new Case(p, nilType, listName + "nil", (_loopElse != null) ? Block.fromExpr(callLoopElse(2)) : Block.newIfNull(null));
            Match match2 = new Match(p, new Call(p, listName + "arg"), new List<AbstractCase>(match2c, match2n))
              {
                @Override
                Match assignToField(Resolution res, Context context, Feature r)
                {
                  return _defunct ? this : super.assignToField(res, context, r);
                }
              };
            prologBlock.add(match1);
            nextItBlock.add(match2);
            prologBlock = prolog2;
            nextItBlock = nextIt2;
            f.setImpl(new Impl(f.impl().pos, next1, Impl.Kind.FieldDef));
            n.setImpl(new Impl(n.impl().pos, next2, Impl.Kind.FieldDef));
            f._isLoopIterator = true;
            f._loopIteratorListName = listName;
            n._isLoopIterator = true;
            n._loopIteratorListName = listName;
          }

        f._isIndexVarUpdatedByLoop = true;
        n._isIndexVarUpdatedByLoop = true;

        names.add(f.baseName());
        prologBlock.add(createInternalIterArgFeature(f, FuzionConstants.ITER_ARG_PREFIX_INIT));
        nextItBlock.add(createInternalIterArgFeature(n, FuzionConstants.ITER_ARG_PREFIX_NEXT));
      }

    // replace names in else clause
    if (_loopElse != null)
      {
        _loopElse[0].code().visit(prefixVisitor(names, FuzionConstants.ITER_ARG_PREFIX_INIT), _loopElse[0]);
        _loopElse[2].code().visit(prefixVisitor(names, FuzionConstants.ITER_ARG_PREFIX_NEXT), _loopElse[2]);
      }

    return new Pair<>(prologBlock, nextItBlock);
  }


  /*
   * This copies the given feature and prefixes
   * the name with prefix.
   *
   * This is done to avoid name clashes with the formal arguments
   * of the tail recursive loop feature.
   */
  private Feature createInternalIterArgFeature(Feature f, String prefix)
  {
    var f1 = new Feature(f.visibility(), f.modifiers(), f.returnType(),
      new List<>(new ParsedName(f.pos(), prefix + (f.baseName().startsWith("#") ? f.baseName().substring(1) : f.baseName()))),
      new List<>(), new List<>(),
      Contract.EMPTY_CONTRACT, f.impl(), null);
    f1._isLoopIterator = f._isLoopIterator;
    f1._loopIteratorListName = f._loopIteratorListName;
    f1._isIndexVarUpdatedByLoop = f._isIndexVarUpdatedByLoop;
    return f1;
  }

}

/* end of file */
