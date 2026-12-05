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
 * Source of class AbstractType
 *
 *---------------------------------------------------------------------*/

package dev.flang.ast;

import static dev.flang.util.FuzionConstants.NO_SELECT;

import java.util.Set;
import java.util.TreeSet;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import dev.flang.util.ANY;
import dev.flang.util.Errors;
import dev.flang.util.FuzionConstants;
import dev.flang.util.HasSourcePosition;
import dev.flang.util.List;
import dev.flang.util.SourcePosition;
import dev.flang.util.StringHelpers;
import dev.flang.util.YesNo;


/**
 * AbstractType represents a Fuzion Type in the front end.  This type might
 * either be part of the abstract syntax tree or part of a binary module file.
 *
 * @author Fridtjof Siebert (siebert@tokiwa.software)
 */
public abstract class AbstractType extends ANY implements Comparable<AbstractType>
{

  /*----------------------------  variables  ----------------------------*/


  /**
   * Cached result of dependsOnGenerics().
   */
  private YesNo _dependsOnGenerics = YesNo.dontKnow;


  /**
   * Cached result of calling usedFeatures(_usedFeatures).
   */
  private Set<AbstractFeature> _usedFeatures = null;



  /*---------------------------  static methods  ---------------------------*/




  /*--------------------------  abstract methods  --------------------------*/


  /**
   * The feature backing the type.
   */
  protected abstract AbstractFeature backingFeature();


  /**
   * For a normal type, this is the list of actual type parameters given to the type.
   *
   * Requires that this is resolved and isPlainType().
   */
  public abstract List<AbstractType> generics();


  /**
   * The outer of this type. May be null.
   *
   * Requires that this is resolved and isPlainType().
   */
  public abstract AbstractType outer();


  /**
   * The mode of the type: ParametricType, ThisType, RefType or ValueType.
   */
  public abstract TypeKind kind();



  /*-----------------------------  methods  -----------------------------*/


  /**
   * @return the generics of this type.
   * In case this is a this-type return the features generics.
   */
  List<AbstractType> actualGenerics()
  {
    return isThisType()
      ? feature().genericsAsActuals()
      : generics();
  }


  /**
   * {@code this} as a value.
   *
   * Requires that at isPlainType().
   */
  public AbstractType asValue()
  {
    if (PRECONDITIONS) require
      (isPlainType());

    throw new Error("asValue() not supported for "+getClass());
  }


  /**
   * This type as a reference.
   *
   * Requires that this is resolved, !isParametricType().
   */
  public AbstractType asRef()
  {
    return asRef(false);
  }


  /**
   * This type as a reference.
   *
   * @param allowForThisType allow this-types to be turned in to a ref-type
   *
   * Requires that this is resolved, !isParametricType().
   */
  public AbstractType asRef(boolean allowForThisType)
  {
    if (PRECONDITIONS) require
      (!(this instanceof UnresolvedType),
       !isParametricType(),
       allowForThisType || !isThisType());

    return switch (kind()) {
      case ParametricType -> throw new Error("asValue not legal for ParametricType");
      case ThisType -> allowForThisType
        ? ResolvedNormalType.create(
            feature().genericsAsActuals(),
            HasSourcePosition.NONE,
            feature().outer().thisType(),
            feature(),
            TypeKind.RefType)
        : Types.t_ERROR;
      case RefType -> this;
      case ValueType ->
        ResolvedNormalType.create(generics(), originalGenericsPos(), outer(), feature(), TypeKind.RefType);
    };
  }


  /**
   * The sourcecode position of the declaration point of this type, or, for
   * unresolved types, the source code position of its use.
   */
  public SourcePosition declarationPos()
  {
    return backingFeature().pos();
  }


  /**
   * For a resolved normal type, return the underlying feature.
   *
   * Requires that this is resolved and !isParametricType().
   *
   * @return the underlying feature.
   */
  public AbstractFeature feature()
  {
    if (PRECONDITIONS) require
      (!(this instanceof UnresolvedType),
       !isParametricType());

    var result = backingFeature();

    if (POSTCONDITIONS) ensure
      (result != null);

    return result;
  }


  /**
   * For a resolved parametric type return the generic.
   *
   * Requires that this is resolved and isParametricType().
   */
  public AbstractFeature typeParameter()
  {
    if (PRECONDITIONS) require
      (!(this instanceof UnresolvedType),
       isParametricType());

    var result = backingFeature();

    if (POSTCONDITIONS) ensure
      (result.isTypeParameter());

    return result;
  }



  /**
   * resolve this type. This is only needed for ast.Type, for fe.LibraryType
   * this is a NOP.
   *
   * @param res the resolution instance.
   *
   * @param context the source code context where this type is used
   */
  AbstractType resolve(Resolution res, Context context)
  {
    return this;
  }


  /**
   * is this a formal generic argument that is open, i.e., the last argument in
   * a formal generic arguments list and followed by ... as A in
   * {@code Function<R,A...>}.
   *
   * This type needs very special treatment, it is allowed only as an argument
   * type of the last argument in an abstract feature declaration.  When
   * replacing generics by actual generics arguments, this gets replaced by a
   * (possibly empty) list of actual types.
   *
   * @return true iff this is an open generic
   */
  public boolean isOpenGeneric()
  {
    return isParametricType() && typeParameter().isOpenTypeParameter();
  }


  /**
   * Check if this is a choice type.
   */
  public boolean isChoice()
  {
    return !isParametricType() && feature().isChoice();
  }


  // cache field
  private final boolean _isParametricType = kind() == TypeKind.ParametricType;
  /**
   * Is this type a generic argument (true) or false backed by a feature (false)?
   */
  public boolean isParametricType()
  {
    return _isParametricType;
  }


  /**
   * Is this a ref-type?
   */
  public boolean isRef()
  {
    return kind() == TypeKind.RefType;
  }


  /**
   * Is this a value-type?
   */
  public boolean isValue()
  {
    return kind() == TypeKind.ValueType;
  }

  /**
   * Is this a this-type?
   */
  public boolean isThisType()
  {
    return kind() == TypeKind.ThisType;
  }


  /**
   * Is this a plain-type, i.e., a value or a ref type created by a feature and
   * actual type parameters?
   */
  public boolean isPlainType()
  {
    return
      !isArtificialType() &&
      switch (kind())
      {
        case RefType, ValueType        -> true;
        case ThisType, ParametricType -> false;
      };
  }


  /**
   * For a resolved type, check if it is a choice type and if so, return the
   * list of choices.
   *
   * @param context the source code context where this Type is used
   */
  List<AbstractType> choiceGenerics(Context context)
  {
    if (PRECONDITIONS) require
      (this instanceof ResolvedType,
       isChoice());

    var g = feature().choiceGenerics();
    return g == null // might be null on previous errors, see #1587
      ? AbstractCall.NO_GENERICS
      : isThisType()
      ? g
      : replaceGenerics(g).map(t -> t.isParametricType() ? t : outer().actualType(t, context));
  }


  /**
   * For a resolved type, check if it is a choice type and if so, return the
   * list of choices.
   */
  public List<AbstractType> choiceGenerics()
  {
    return choiceGenerics(Context.NONE);
  }


  /**
   * Check if this or any of its generic arguments is or contains Types.t_ERROR.
   */
  public boolean containsError()
  {
    boolean result = false;
    if (this == Types.t_ERROR)
      {
        result = true;
      }
    else if (isPlainType())
      {
        for (var t: generics())
          {
            if (CHECKS) check
              (Errors.any() || t != null);
            result = result || t == null || t.containsError();
          }
      }

    if (POSTCONDITIONS) ensure
      (!result || Errors.any());

    return result;
  }


  /**
   * Check if this or any of its generic arguments contains an artificial type.
   */
  public boolean containsArtificialType()
  {
    boolean result = false;
    if (isArtificialType())
      {
        result = true;
      }
    else if (isPlainType())
      {
        for (var t: generics())
          {
            result = result || t == null || t.containsArtificialType();
          }
      }
    return result;
  }


  /**
   * Check if this or any of its generic arguments is {@code Types.t_UNDEFINED},
   * {@code Types.t_ERROR}, or {@code Types.t_FORWARD_CYCLIC}.
   *
   * @param except index of a generic argument should be ignored, it may be
   * {@code Types.t_UNDEFINED}.  This is used in a lambda {@code x -> f x} of
   * type {@code Function<R,X>} when {@code R} is unknown and to be inferred. -1
   * to not ignore any argument.
   *
   * @return true if this depends on {@code Types.t_UNDEFINED}, {@code
   * Types.t_ERROR}, or {@code Types.t_FORWARD_CYCLIC} except for type parameter
   * #{@code except} being {@code Types.t_UNDEFINED}.
   */
  public boolean containsUndefined(int except)
  {
    if (PRECONDITIONS) require
      (except == -1 || except >= 0 && except <= generics().size());

    boolean result = false;
    if (isArtificialType())
      {
        result = true;
      }
    else if (isPlainType())
      {
        int ix = 0;
        for (var t: generics())
          {
            if (CHECKS) check
              (Errors.any() || t != null);
            result = result || t != null && t.isArtificialType() && (ix != except || t != Types.t_UNDEFINED);
            ix++;
          }
      }

    return result;
  }


  /**
   * Check if this or any of its generic arguments is {@code Types.t_UNDEFINED},
   * {@code Types.t_ERROR}, or {@code Types.t_FORWARD_CYCLIC}.
   *
   * @return true if this depends on {@code Types.t_UNDEFINED}, {@code
   * Types.t_ERROR}, or {@code Types.t_FORWARD_CYCLIC}.
   */
  public boolean containsUndefined()
  {
    return containsUndefined(-1);
  }

  /**
   * Is actual assignable to this?
   *
   * @param actual the actual type.
   */
  public YesNo isAssignableFrom(AbstractType actual)
  {
    return isAssignableFrom(actual, Context.NONE, true, true, null);
  }


  /**
   * Is actual assignable to this?
   *
   * @param actual the actual type.
   */
  YesNo isAssignableFrom(AbstractType actual, Context context)
  {
    return isAssignableFrom(actual, context, true, true, null);
  }


  /**
   * Is actual assignable to this without the need for tagging?
   *
   * @param actual the actual type.
   */
  YesNo isAssignableFromWithoutTagging(AbstractType actual, Context context)
  {
    return isAssignableFrom(actual, context, true, false, null);
  }


  /**
   * Check if a value of static type actual can be assigned to a field of static
   * type this.  This performs static type checking, i.e., the types may still
   * be or depend on generic parameters.
   *
   * @param actual the actual type.
   */
  public YesNo isAssignableFromWithoutBoxing(AbstractType actual)
  {
    return isAssignableFrom(actual, Context.NONE, false, true, null);
  }


  /**
   * Check if a value of static type actual can be assigned to a field of static
   * type this.  This performs static type checking, i.e., the types may still
   * be or depend on generic parameters.
   *
   * @param actual the actual type.
   *
   * @param context the source code context where this Type is used
   */
  YesNo isAssignableFromWithoutBoxing(AbstractType actual, Context context)
  {
    return isAssignableFrom(actual, context, false, true, null);
  }


  /**
   * Is actual assignable to this without the need for tagging?
   *
   * @param actual the actual type.
   */
  public YesNo isAssignableFromWithoutTagging(AbstractType actual)
  {
    return isAssignableFromWithoutTagging(actual, Context.NONE);
  }


  /**
   * Is actual assignable to this without the need for tagging/boxing?
   *
   * @param actual the actual type.
   */
  public YesNo isAssignableFromDirectly(AbstractType actual)
  {
    return isAssignableFrom(actual, Context.NONE, false, false, null);
  }


  /**
   * Check if a value of static type actual can be assigned to a field of static
   * type this.  This performs static type checking, i.e., the types may still
   * be or depend on generic parameters.
   *
   * @param actual the actual type.
   *
   * @param context the source code context where this Type is used
   *
   * @param assignableTo in case we want to show all types actual is assignable
   * to in an error message, this collects those types.
   *
   * @return
   *  - yes      if assignable
   *  - no       if not assignable
   *  - dontKnow if contains error
   */
  YesNo isAssignableFrom(AbstractType actual, Context context, boolean allowBoxing, boolean allowTagging, Set<AbstractType> assignableTo)
  {
    if (PRECONDITIONS) require
      (this  .isParametricType() || this  .feature() != null || Errors.any(),
       actual.isParametricType() || actual.feature() != null || Errors.any());

    return isArtificialType() || actual.isArtificialType()
      ? YesNo.dontKnow
      : YesNo.fromBool(assignable(actual, context, allowBoxing, allowTagging, assignableTo));
  }


  /**
   * This method contains the logic of the assignability rules for the Fuzion language.
   *
   * @param actual the actual type.
   *
   * @param context the source code context where this Type is used
   *
   * @param allowBoxing is boxing allowed when determining assignability?
   *
   * @param allowTagging is tagging allowed when determining assignability?
   *
   * @param assignableTo in case we want to show all types actual is assignable
   * to in an error message, this collects those types.
   *
   * @return true if actual is assignable to this, false otherwise.
   */
  /*
// tag::fuzion_rule_TYPE_SYSTEM_ASSIGNABLE_FROM[]
NYI: UNDER DEVELOPMENT:
// end::fuzion_rule_TYPE_SYSTEM_ASSIGNABLE_FROM[]
   */
  private boolean assignable(AbstractType actual, Context context, boolean allowBoxing, boolean allowTagging, Set<AbstractType> assignableTo)
  {
    if (assignableTo != null)
      {
        assignableTo.add(actual);
      }

    // case 1: exactly same types
    // case 2: assigning void is always allowed
    var result = compareTo(actual) == 0 || actual.isVoid();
    // case 3: we are dealing with references
    if (!result && isRef() && actual.isRef())
      {
        for (var p: actual.feature().inherits())
          {
            var pt = actual.actualType(p.type(), context).asRef();
            result = pt != actual && assignable(pt, context, false, false, assignableTo);
            // until result
            if (result) { break; }
          }
      }
    // case 4: tagging is allowed and actual is one of the - potentially nested - choices
    if (!result)
      {
        /* Check if tagging would make this assignment possible as in
         *
         *     x option i64 := nil
         *
         * or, using a type feature with relay type as result
         *
         *     trit : choice true_ false_ nil is
         *
         *       type.yes trit.this => true_
         *
         */
        var tt = relayTypeAsThisType();
        result = allowTagging && tt.isChoice() && tt.isChoiceMatch(actual, context);
      }
    if (!result)
      {
        result = allowBoxing &&
          (switch (actual.kind())
            {

              case ParametricType ->
                {
                  var constraint = actual.typeParameter().constraint(context);
                  yield switch (constraint.kind()) {
    // case 5: boxing is allowed, actual is a type parameter whose constraint is a parametric type, check assignable for this parametric type
    // NYI: UNDER DEVELOPMENT: currently Constraints for type parameter must not be a type parameters
                    case ParametricType -> false; // assignable(constraint, context, allowBoxing, allowTagging, assignableTo);
                    case ThisType -> false;
    // case 6: boxing is allowed, actual is a type parameter and the boxed constraint is directly assignable
                    case RefType, ValueType -> assignable(constraint.asRef(), context, false, false, assignableTo);
                  };
                }
              case RefType -> false; // break recursion
    // case 7: boxing is allowed, actual is a this type
    //
    //      example where we consider the this type to be a ref and then tag
    //      this   : choice (Sequence u8) String
    //      actual : String.this
    //
              case ThisType -> assignable(actual.asRef(true), context, false, allowTagging, assignableTo);
    // case 8: boxing is allowed, actual is a value type and the boxed value is assignable (potentially via tagging)
    //
    //     example where we need to box (to Finger_Tree) then tag (to option):
    //     this   : option (container.Finger_Tree T)
    //     actual : container.single T
    //
              case ValueType -> assignable(actual.asRef(), context, false, allowTagging, assignableTo);
            });
      }
    return result;
  }


  /**
   * check if t is an artificial type like t_ERROR
   */
  public boolean isArtificialType()
  {
    return artificialBuiltInID() != 0;
  }


  /**
   * Helper for isAssignableFrom: check if this is a choice type and actual is
   * assignable to one of the generic arguments to this choice.
   *
   * @return true iff this is a choice and actual is assignable to one of the
   * generic arguments of this choice.
   *
   * @param context the source code context where this Type is used
   */
  private boolean isChoiceMatch(AbstractType actual, Context context)
  {
    if (PRECONDITIONS) require
      (isChoice());

    boolean result = false;
    for (var t : choiceGenerics(context))
      {
        if (CHECKS) check
          (Errors.any() || t != null);
        result = result || t != null && t.isAssignableFromWithoutBoxing(actual, context).yes();
      }
    return result;
  }


  /**
   * Check if actual can be assigned to a type parameter with
   * constraint this.
   *
   * @param context the source code context where this Type is used
   *
   * @param actual the actual type.
   *
   * @param assignableTo if non-null, this will collect all constraint types
   * that `actual` is assignable to. Use for error messages.
   */
  private boolean constraintSatisfiedBy(Context context,
                                        AbstractType actual,
                                        Set<AbstractType> assignableTo)
  {
    if (PRECONDITIONS) require
      (this  .isParametricType() || this  .feature() != null || Errors.any(),
       actual.isParametricType() || actual.feature() != null || Errors.any(),
       Errors.any() || this != Types.t_ERROR && actual != Types.t_ERROR);

    if (assignableTo != null)
      {
        assignableTo.add(actual);
      }

    var result = containsError() ||
        actual.containsError()   ||
        this.compareTo(actual) == 0;

    if (!result)
      {
        result = switch (kind())
          {
            /**
             * we do not support parametric type constraints and this-types
             */
            case ParametricType, ThisType -> false;
            case ValueType, RefType ->
              switch (actual.kind())
                {
                /**
                 * e.g.:
                 *
                 * this: 'T : property.orderable'
                 * actual: 'I : integer'
                 */
                case ParametricType ->
                  constraintSatisfiedBy(context, actual.typeParameter().constraint(context), assignableTo)
                  // self recursive TP, structurally equal, e.g.:
                  // this:   'W: p W'
                  // actual: 'A: p A'
                  || compareTo(actual.typeParameter().constraint(context), true) == 0;
                /**
                 * e.g.:
                 *
                 * this: 'TP : property.orderable'
                 * actual: 'integer'
                 */
                case ValueType, RefType ->
                  // via some feature that actual inherits
                  actual.feature().inherits().stream().anyMatch(p ->
                    {
                      var pa = actual.actualType(p.type());
                      return pa!=actual && constraintSatisfiedBy(context, pa, assignableTo);
                    });
                /**
                 * e.g.:
                 *
                 * this: 'TP : concur.thread_pool'
                 * actual: 'my_thread_pool.this'
                 */
                case ThisType ->
                  constraintSatisfiedBy(context, actual.feature().selfType(), assignableTo);
                };
          };
      }
    return result;
  }


  /**
   * Check if a type parameter actual can be assigned to a type parameter with
   * constraint this.
   *
   * @param actual the actual type.
   */
  public boolean constraintSatisfiedBy(AbstractType actual)
  {
    return constraintSatisfiedBy(Context.NONE, actual, null);
  }


  /**
   * Replace generic types used in given List of types by the actual generic arguments
   * given as actualGenerics.
   *
   * @param f the feature the generics belong to.
   *
   * @param genericsToReplace a list of possibly generic types
   *
   * @param actualGenerics the actual generics that should replace the
   * formal generics found in genericsToReplace.
   *
   * @return a new list of types with all formal generic arguments from this
   * replaced by the corresponding actualGenerics entry.
   */
  private static List<AbstractType> applyTypePars(AbstractFeature f,
                                                  List<AbstractType> genericsToReplace,
                                                  List<AbstractType> actualGenerics)
  {
    if (PRECONDITIONS) require
      (Errors.any() ||
       f.generics().sizeMatches(actualGenerics),
       genericsToReplace != null);

    return genericsToReplace.flatMap
      (t ->
       { // This is eventually called from `applyTypeParsMaybeOpen`, so we
         // cannot replace the following code by a call to
         // `applyTypeParsMaybeOpen`.
         var tp = t.matchingTypeParameter(f);
         return
           (tp != null && tp.isOpenTypeParameter())
           ? tp.replaceOpen(actualGenerics)
           : new List<>(t.applyTypePars(f, actualGenerics, NO_SELECT));
       });
  }


  /**
   * Check if type this depends on a formal type parameters of f. If so,
   * replace the type parameter by the corresponding type from actualTypes.
   *
   * @param f the feature actualGenerics belong to.
   *
   * @param actualTypes the actual type parameters
   *
   * @return the list of resulting types after applying actualTypes for f's type
   * parameters to this.  In case this is an open type parameter, this list
   * might be of any length, including empty, otherwise the list will have
   * exactly one element.
   */
  List<AbstractType> applyTypeParsMaybeOpen(AbstractFeature f,
                                            List<AbstractType> actualTypes,
                                            int select)
  {
    return isOpenGeneric() && typeParameter().outer() == f && select == NO_SELECT
      ? typeParameter().replaceOpen(actualTypes)
      : new List<>(applyTypePars(f, actualTypes, select));
  }


  /**
   * Convenience wrapper for applyTypeParsMaybeOpen for a given target type
   * t. If t is a plain type, apply t's feature and type parameters to this.
   *
   * @param t the type describing the feature and actual type parameters to apply.
   *
   * @return the list of resulting types after applying t's actual type
   * parameters to this. In case this is an open type parameter, this list might
   * be of any length, including empty, otherwise the list will have exactly one
   * element.
   */
  List<AbstractType> applyTypeParsMaybeOpen(AbstractType t)
  {
    return t.isPlainType() ? applyTypeParsMaybeOpen(t.feature(), t.generics(), NO_SELECT)
                           : new List<>(t);
  }


  /**
   * Replace formal generics from this type's feature in given list by the
   * actual generic arguments of this type.
   *
   * @param genericsToReplace a list of possibly generic types
   *
   * @return a new list of types with all formal generic arguments from
   * feature() replaced by the corresponding generics entry of this type.
   */
  public List<AbstractType> replaceGenerics(List<AbstractType> genericsToReplace)
  {
    if (PRECONDITIONS) require
      (isPlainType(),
       Errors.any() ||
       feature().generics().sizeMatches(generics()),
       genericsToReplace != null);

    return applyTypePars(feature(), genericsToReplace, generics());
  }


  /**
   * Does this type depend on generics?
   * The outer of this type may still depend on generics
   */
  public boolean dependsOnGenericsNoOuter()
  {
    return switch (kind())
      {
      case ParametricType -> true;
      case RefType, ValueType, ThisType ->
        {
          var result = false;
          for (var t: generics())
            {
              if (CHECKS) check
                (Errors.any() || t != null);
              if (t != null &&
                  t.dependsOnGenerics())
                {
                  result = true;
                }
            }
          yield result;
        }
      };
  }


  /**
   * Does this type (or its outer type) depend on generics. If not, applyTypePars()
   * will not need to do anything on this.
   */
  public boolean dependsOnGenerics()
  {
    YesNo result = _dependsOnGenerics;
    if (result == YesNo.dontKnow)
      {
        result = switch (kind())
          {
          case ParametricType, ThisType -> YesNo.yes;
          case RefType, ValueType ->
            {
              var res = YesNo.no;
              for (var t: generics())
                {
                  if (CHECKS) check
                    (Errors.any() || t != null);
                  if (t != null &&
                      t.dependsOnGenerics())
                    {
                      res = YesNo.yes;
                    }
                }
              if (outer() != null && outer().dependsOnGenerics())
                {
                  res = YesNo.yes;
                }
              yield res;
            }
          };
        _dependsOnGenerics = result;
      }
    return result == YesNo.yes;
  }


  /**
   * Replace generic types used by this type by the actual types given in
   * target.
   *
   * @param target a target type this is used in
   *
   * @return this with all generic arguments from target.feature._generics
   * replaced by target._generics.
   */
  AbstractType applyTypePars(AbstractType target)
  {
    if (PRECONDITIONS) require
      (target != null,
       Errors.any() || !isOpenGeneric(),
       Errors.any() || target.isParametricType() || target.isThisType() || target.feature().generics().sizeMatches(target.generics()));

    var result = this;
    if (dependsOnGenerics())
      {
        var effectiveTargetType = target.selfOrConstraint(Context.NONE);
        result = switch(effectiveTargetType.kind())
          {
            case ParametricType -> throw new Error("unexpected case in applyTypePars");
            case ThisType -> applyTypePars(effectiveTargetType.feature(), effectiveTargetType.feature().genericsAsActuals());
            case ValueType, RefType ->
              {
                var res = applyTypePars(effectiveTargetType.feature(), effectiveTargetType.generics());
                yield effectiveTargetType.outer() != null
                  ? res.applyTypePars(effectiveTargetType.outer())
                  : res;
              }
          };
      }

    if (POSTCONDITIONS) ensure
      (this == Types.t_UNDEFINED || result != Types.t_UNDEFINED,
       result != null);

    return result;
  }


  /**
   * Check if type this depends on a formal generic parameter of f. If so,
   * replace t by the corresponding actual generic parameter from the list
   * provided.
   *
   * @param f the feature actualGenerics belong to.
   *
   * @param actualGenerics the actual generic parameters
   *
   * @return t iff t does not depend on a formal generic parameter of this,
   * otherwise the type that results by replacing all formal generic parameters
   * of this in t by the corresponding type from actualGenerics.
   */
  public AbstractType applyTypePars(AbstractFeature f, List<AbstractType> actualGenerics)
  {
    if (PRECONDITIONS) require
      (Errors.any() || f.generics().sizeMatches(actualGenerics));

    AbstractType result = applyTypePars(f, actualGenerics, NO_SELECT);

    if (!actualGenerics.contains(Types.t_UNDEFINED))
      {
        if (CHECKS) check
          (this == Types.t_UNDEFINED || result != Types.t_UNDEFINED);

        actualGenerics.freeze();
      }

    if (POSTCONDITIONS) ensure
      (result != null);

    return result;
  }


  /**
   * Is this the type of a type feature, e.g., the type of {@code (list
   * i32).type}. Will return false for an instance of Type for which this is
   * still unknown since {@code Type.resolve()} was not called yet.
   */
  boolean isCotypeType()
  {
    return !isParametricType() && feature().isCotype();
  }


  /**
   * Check if type t depends on a formal generic parameter of this. If so,
   * replace t by the corresponding actual generic parameter from the list
   * provided.
   *
   * @param f the feature actualGenerics belong to.
   *
   * @param actualGenerics the actual generic parameters
   *
   * @param select true iff this is an open generic type and we select a given
   * actual generic.
   *
   * @return t iff t does not depend on a formal generic parameter of this,
   * otherwise the type that results by replacing all formal generic parameters
   * of this in t by the corresponding type from actualGenerics.
   */
  public AbstractType applyTypePars(AbstractFeature f,
                                    List<AbstractType> actualGenerics,
                                    int select)
  {
    return applyTypePars(f, actualGenerics, select, null);
  }


  /**
   * Is this a type parameter of given feature {@code f}, including a type parameter
   * of {@code f}'s cotype.
   *
   * @param f a feature
   *
   * @return the actual type parameter feature corresponding to {@code this} or {@code null}
   * if {@code this} is not a type parameter of {@code f} or {@code f}'s cotype.
   */
  private AbstractFeature matchingTypeParameter(AbstractFeature f)
  {
    return switch (kind())
      {
      case RefType, ValueType, ThisType -> null;
      case ParametricType ->
        {
          var tp = f.isCotype()
            ? typeParameter().cotypeGeneric()
            : typeParameter().cotypeOriginGeneric();
          yield f.generics() == tp.outer().generics()
            ? tp
            : null;
        }
      };
  }


  /**
   * Check if type t depends on a formal generic parameter of this. If so,
   * replace t by the corresponding actual generic parameter from the list
   * provided.
   *
   * @param f the feature actualGenerics belong to.
   *
   * @param actualGenerics the actual generic parameters
   *
   * @param select true iff this is an open generic type and we select a given
   * actual generic.
   *
   * @param forOuter in case we replace an outer type that is a type parameter
   * as in {@code T.i}, forOuter gives the original outer feature  of {@code i} such that {@code T}
   * can be replaced with the corresponding actual type that inherits from that
   * outer type. {@code null} in case we are not handling an outer type.
   *
   * @return t iff t does not depend on a formal generic parameter of this,
   * otherwise the type that results by replacing all formal generic parameters
   * of this in t by the corresponding type from actualGenerics.
   */
  private AbstractType applyTypePars(AbstractFeature f,
                                     List<AbstractType> actualGenerics,
                                     int select,
                                     AbstractFeature forOuter)
  {
    if (PRECONDITIONS) require
      (f != null,
       actualGenerics != null);

    return switch (kind())
      {
        case ParametricType ->
          {
            var result = this;
            var g = matchingTypeParameter(f);
            if (g != null)  // if this is a formal generic defined by f, then replace it by the actual generic:
              {
                if (g.isOpenTypeParameter())
                  {
                    var tl = g.replaceOpen(actualGenerics);
                    if (select >= 0 && select < tl.size())
                      {
                        result = tl.get(select);
                      }
                    else if (select == NO_SELECT && tl.size() == 1 && tl.get(0).isOpenGeneric())
                      {
                        result = tl.get(0);
                      }
                    else
                      {
                        if (CHECKS) check
                          (Errors.any());
                        result = Types.t_ERROR;
                      }
                  }
                else
                  {
                    result = g.replace(actualGenerics);
                  }
                while (result != Types.t_ERROR && forOuter != null && !result.isParametricType() && !result.feature().inheritsFrom(forOuter))
                  {
                    result = result.outer();
                    if (CHECKS) check
                      (Errors.any() || result != null);
                    if (result == null)
                      {
                        result = Types.t_ERROR;
                      }
                  }
              }
            yield result;
          }
        case RefType, ValueType ->
          {
            var result = this;

            var g1 = generics();
            var g2 = applyTypePars(f, g1, actualGenerics);
            var g3 = g2;
            if (isCotypeType())
              {
                /* A cotype has the actual underlying type as its first type parameter
                 * {@code RELAY_TYPE} in addition to the type parameters of the original type.
                 *
                 * In case this is a cotype, determine the actual types for the types in {@code g2}
                 * by applying the actual type parameters passed to {@code RELAY_TYPE}.
                 */
                var this_type = g2.get(0);
                g3 = g2.map(x -> x == this_type                ||        // leave first type parameter unchanged
                                 this_type.isParametricType()    ? x    // no actuals to apply in a generic arg
                                                                 : this_type.actualType(x));
              }

            var o1 = outer();
            var o2 = o1 != null ? o1.applyTypePars(f, actualGenerics, select, feature().outer())
                                : null;

            if (g3 != g1 || o2 != o1)
              {
                var hasError = o2 == Types.t_ERROR;
                for (var t : g3)
                  {
                    hasError = hasError || (t == Types.t_ERROR);
                  }
                result = hasError ? Types.t_ERROR : result.replaceGenericsAndOuter(g3, o2);
              }
            yield result;
          }
        case ThisType -> this;
      };
  }


  /**
   * For a type that is not a type parameter, create a new variant using given
   * actual generics and outer type.
   *
   * This performs checking for t_ERROR and `o.isVoid()`, it will call `replaceGenericsAndOuter0()'
   * that must be redefined by normal type implementations.
   *
   * @param g the new actual generics to be used
   *
   * @param o the new outer type to be used (which may also differ in its
   * actual generics).
   *
   * @return a new type with same feature(), but using g/o as generics
   * and outer type.
   */
  public final AbstractType replaceGenericsAndOuter(List<AbstractType> g, AbstractType o)
  {
    if (PRECONDITIONS) require
      (isPlainType(),
       this instanceof ResolvedType,
       feature().generics().sizeMatches(g));

    return o == Types.t_ERROR || g.contains(Types.t_ERROR) ? Types.t_ERROR :
           o.isVoid()                                      ? o
                                                           : replaceGenericsAndOuter0(g, o);
  }


  /**
   * For a type that is not a type parameter, create a new variant using given
   * actual generics and outer type.
   *
   * This is meant to be called only from {@code replaceGenericsAndOuter}, not directly. This is to
   * be redefined for actual normal types.
   *
   * @param g the new actual generics to be used
   *
   * @param o the new outer type to be used (which may also differ in its
   * actual generics).
   *
   * @return a new type with same feature(), but using g/o as generics
   * and outer type.
   */
  protected AbstractType replaceGenericsAndOuter0(List<AbstractType> g, AbstractType o)
  {
    if (PRECONDITIONS) require
      (isPlainType(),
       this instanceof ResolvedType,
       feature().generics().sizeMatches(g));

    throw new Error("replaceGenericsAndOuter not supported for "+getClass());
  }


  /**
   * Use this type as a target type for a call using type {@code t} and determine the
   * actual type corresponding to {@code t}. For this, type parameters used in {@code t} are
   * replaced by the actual type parameters in {@code this} and {@code this.type} within {@code t}
   * will be replaced by the actual type in {@code this}.
   *
   * @param t a type, must not be an open generic.
   *
   * @param context the source code context where this Type is used
   *
   * @return t with type parameters replaced by the corresponding actual type
   * parameters in {@code this} and {@code this.type}s replaced by the corresponding actual
   * type in {@code this}.
   */
  AbstractType actualType(AbstractType t, Context context)
  {
    if (PRECONDITIONS) require
      (!isParametricType(),
       !t.isOpenGeneric());

    return t.applyTypePars(this)
      .replace_this_type_by_actual_outer(this, null, context);
  }


  /**
   * Use this type as a target type for a call using type {@code t} and determine the
   * actual type corresponding to {@code t}. For this, type parameters used in {@code t} are
   * replaced by the actual type parameters in {@code this} and {@code this.type} within {@code t}
   * will be replaced by the actual type in {@code this}.
   *
   * @param t a type, must not be an open generic.
   *
   * @return t with type parameters replaced by the corresponding actual type
   * parameters in {@code this} and {@code this.type}s replaced by the corresponding actual
   * type in {@code this}.
   */
  public AbstractType actualType(AbstractType t)
  {
    return actualType(t, Context.NONE);
  }


  /**
   * visit all the expressions within this feature.
   *
   * @param v the visitor instance that defines an action to be performed on
   * visited objects.
   *
   * @param outerfeat the feature surrounding this expression.
   */
  public AbstractType visit(FeatureVisitor v, AbstractFeature outerfeat)
  {
    return v.action(this);
  }


  /**
   * Check if this is a choice and exactly one variant of the choice matches the
   * given predicate. If so, return that variant.
   *
   * @param p a predicate over AbstractType
   *
   * @param context the source code context where this Type is used
   *
   * @return the single choice type for which p holds, this if this is not a
   * choice or the number of matches is not 1.
   */
  AbstractType findInChoice(Predicate<AbstractType> p, Context context)
  {
    return choices(context)
      .filter(p)
      .collect(Collectors.reducing((a, b) -> null))  // get single element or null if multiple
      .orElse(this);
  }


  /**
   * isLambdaTargetButNotLazy checks if this is can be the target of a lambda expressions,
   * e.g., {@code (i32, i32) -> String}, but is not a lazy value.
   *
   * @return true iff this is a function type but not a {@code Lazy}.
   */
  public boolean isLambdaTargetButNotLazy(Resolution res)
  {
    return
      this != Types.t_ERROR &&
      isLambdaTarget(res) &&
      !isLazyType();
  }


  /**
   * Check if this is a possible target for a lambda expression.
   *
   * @param res Resolution instance.
   *
   * @return true iff this type may be the target of a lambda expression.
   */
  public boolean isLambdaTarget(Resolution res)
  {
    return res._module
      .findLambdaTarget(selfOrConstraint(res, Context.NONE).feature()) != null;
  }


  /**
   * Check if this a type created for a lambda expression.
   *
   * @return true if this is a type created for a lambda expression.
   */
  public boolean isLambda()
  {
    return
      isPlainType() &&
      // NYI: UNDER DEVELOPMENT: Replace String comparison by a flag or similar
      feature().baseName().startsWith(FuzionConstants.LAMBDA_PREFIX);
  }


  /**
   * Check if this any function type, i.e., inherits directly or indirectly from
   * {@code Function}.
   *
   * @return true if this is a type based on a feature that is or inherits from {@code Function}.
   */
  public boolean isFunctionType(Resolution res)
  {
    return isLambdaTarget(res) || isLambda();
  }


  /**
   * If this is a choice type, extract function type that might be one of the
   * choices.
   *
   * @param context the source code context where this Type is used
   *
   * @return if this is a choice and there is exactly one choice for which
   * isFunctionType() holds, return that type, otherwise return this.
   */
  AbstractType functionTypeFromChoice(Resolution res, Context context)
  {
    return findInChoice(cg -> cg.isFunctionType(res), context);
  }


  /**
   * For a lambda target (@see isLambdaTarget()), hand down a type from the
   * lambda target signature and hand it down along the inheritance chain down
   * to this type and apply this type's type parameters.
   *
   * @param res the resolution instance.
   *
   * @param t the original type used by the lambda target.
   *
   * @return the resulting type.
   */
  List<AbstractType> lambdaTargetHandDownType(Resolution res, AbstractType t)
  {
    if (PRECONDITIONS) require
      (isLambdaTarget(res));

    return res._module
      .findLambdaTarget(selfOrConstraint(res, Context.NONE).feature())
      .outer()
      .handDownAndApply(new List<>(t), this);
  }


  /**
   * For a lambda target (@see isLambdaTarget()), return the actual argument
   * types as seen by this type.
   *
   * @param res the resolution instance.
   *
   * @return the argument types.
   */
  List<AbstractType> lambdaTargetArgumentTypes(Resolution res)
  {
    if (PRECONDITIONS) require
      (isLambdaTarget(res));

    return res._module
      .findLambdaTarget(selfOrConstraint(res, Context.NONE).feature())
      .valueArguments()
      .flatMap2(a -> lambdaTargetHandDownType(res, a.resultTypeIfPresentUrgent(res, true)));
  }


  /**
   * For a lambda target (@see isLambdaTarget()), return the actual result type
   * as seen by this type.
   *
   * @param res the resolution instance.
   *
   * @return the result type.
   */
  AbstractType lambdaTargetResultType(Resolution res)
  {
    if (PRECONDITIONS) require
      (isLambdaTarget(res));

    var cl = res._module.findLambdaTarget(selfOrConstraint(res, Context.NONE).feature());
    return lambdaTargetHandDownType(res, cl.resultTypeIfPresentUrgent(res, true))
      .getFirstOrElse(Types.t_ERROR);
  }


  /**
   * If this is a lambdaTarget and the formal result type is a type parameter,
   * return this type parameter.
   *
   * ex. in the following code
   *
   *     x(T type, f Function (option T) i32)
   *     =>
   *       say (f.call 32)
   *
   *     x (i -> i.as_string)
   *
   * for the lambda {@code i -> i.as_string}, this will return {@code Function.R}.
   *
   * This is used by {@code Call.inferGenericLambdaResult} and {@code Function.propagateTypeAndInferResult} to
   * determine that {@code T} must be {@code String}.
   *
   * @param res the resolution instance
   *
   * @return null if the formal result type is not a type parameter, otherwise
   * that type parameter, i.e. {@code Function.R} in the example above.
   */
  AbstractFeature lambdaTargetResultTypeParameter(Resolution res)
  {
    if (PRECONDITIONS) require
      (isLambdaTarget(res));

    AbstractFeature result = null;

    var soc = selfOrConstraint(res, Context.NONE);
    var f = soc.feature();

    var g = soc.replaceGenericsAndOuter(f.genericsAsActuals(), soc.outer())
      .lambdaTargetResultType(res);

    if (g.isParametricType() && g.typeParameter().outer() == f)
      {
        result = g.typeParameter();
      }
    return result;
  }


  /**
   * For a lambda target (@see isLambdaTarget()), return the actual arity of the
   * lambda.
   *
   * @return the number of arguments to be passed to this function type.
   */
  int arity(Resolution res)
  {
    if (PRECONDITIONS) require
      (isLambdaTarget(res));

    return lambdaTargetArgumentTypes(res).size();
  }


  /**
   * isLazyType checks if this is a lazy function type.
   *
   * @return true iff this is a lazy type
   */
  public boolean isLazyType()
  {
    return
      this != Types.t_ERROR &&
      isPlainType() &&
      feature() == Types.resolved.f_Lazy;
  }


  /**
   * Find a type that is assignable from values of two types, this and t. If no
   * such type exists, return Types.t_ERROR.
   *
   * @param that another type or null
   *
   * @param context the source code context where this Type is used
   *
   * @return a type that is assignable both from this and that, or Types.t_ERROR if none
   * exists.
   */
  AbstractType commonSupertype(AbstractType that, Context context)
  {
        /*
    // tag::fuzion_rule_TYPE_SYSTEM_COMMON_SUPERTYPE[]
Here is how to find the common super type of two types.

1. One of the types is void
+
result is the other type.

2. first type is assignable from second type (boxing and/or tagging is allowed)
+
result is the first type

3. second type is assignable from first type (boxing and/or tagging is allowed)
+
result is the second type

4. none if the above applies
+
there is no common super type of the two types (Types.t_ERROR)
    // end::fuzion_rule_TYPE_SYSTEM_COMMON_SUPERTYPE[]
        */
    AbstractType result =
      this == Types.t_ERROR                        ? Types.t_ERROR     :
      that == Types.t_ERROR                        ? Types.t_ERROR     :
      that == null                                 ? Types.t_ERROR     :
      this.isVoid()                                ? that              :
      that.isVoid()                                ? this              :
      this.isAssignableFrom(that, context).yes()   ? this :
      that.isAssignableFrom(this, context).yes()   ? that : Types.t_ERROR;

    if (POSTCONDITIONS) ensure
      (result == Types.t_ERROR     ||
       this.isVoid() && result == that ||
       that.isVoid() && result == this ||
       result.isAssignableFrom(this, context).yes() &&
       result.isAssignableFrom(that, context).yes());

    return result;
  }


  /**
   * Is this the type denoting {@code void}?
   */
  public boolean isVoid()
  {
    return Types.resolved != null && compareTo(Types.resolved.t_void) == 0;
  }


  /**
   * Compare this to other for creating unique types.
   */
  @Override
  public int compareTo(AbstractType other)
  {
    return compareTo(other, false);
  }


  /**
   * Compare this to other ignoring the outer type. This is used for created in
   * clazzes when the outer clazz is known.
   */
  int compareToIgnoreOuter(AbstractType other)
  {
    return compareToIgnoreOuter(other, false);
  }


  /**
   * Compare this to other for creating unique types.
   */
  private int compareTo(AbstractType other, boolean considerSelfReferenceSame)
  {
    if (PRECONDITIONS) require
      (other != null,
       (this  instanceof ResolvedType),
       (other instanceof ResolvedType));

    int result = compareToIgnoreOuter(other, considerSelfReferenceSame);
    if (result == 0 && isPlainType())
      {
        var to = this .outer();
        var oo = other.outer();
        result =
          (to == null && oo == null) ?  0 :
          (to == null && oo != null) ? -1 :
          (to != null && oo == null) ? +1 : to.compareTo(oo);
      }
    return result;
  }


  /**
   * Compare this to other ignoring the outer type. This is used for created in
   * clazzes when the outer clazz is known.
   */
  private int compareToIgnoreOuter(AbstractType other, boolean considerSelfReferenceSame)
  {
    if (PRECONDITIONS) require
      (other != null,
       (this  instanceof ResolvedType),
       (other instanceof ResolvedType));

    int result = 0;

    if (this != other)
      {
        result = kind().compareTo(other.kind());
        if (result == 0)
          {
            result = normalizeCoTypeTypeParameter(backingFeature())
                        .compareTo(normalizeCoTypeTypeParameter(other.backingFeature()));
          }
        if (result == 0 && isPlainType() /* no need for this since kind=o.kind :  && other.isPlainType()  */)
          {
            if (generics().size() != other.generics().size())  // this may happen for open generics lists
              {
                result = generics().size() < other.generics().size() ? -1 : +1;
              }
            else
              {
                var tg = generics().iterator();
                var og = other.generics().iterator();
                while (tg.hasNext() && result == 0)
                  {
                    var tgt = tg.next();
                    var ogt = og.next();

                    if (CHECKS) check
                      (Errors.any() || tgt != null && ogt != null);

                    if (tgt != null && ogt != null)
                      {
                        result = tgt.compareTo(ogt);
                        // this : 'p W' where 'W: p W'
                        // other: 'p A' where 'A: p A'
                        // we are comparing W and A and consider them to be the same
                        // if their constraints both refer to this or other respectively.
                        if (result != 0 &&
                            considerSelfReferenceSame &&
                            tgt.isParametricType() &&
                            ogt.isParametricType() &&
                            tgt.typeParameter().constraint(Context.NONE) == this &&
                            ogt.typeParameter().constraint(Context.NONE) == other)
                          {
                            result = 0;
                          }
                      }
                  }
              }
          }
        if (result == 0)
          {
            result = artificialBuiltInID() - other.artificialBuiltInID();
          }
      }

    if (POSTCONDITIONS) ensure
      (result != 0 || kind() == other.kind());

    return result;
  }


  /**
   * NYI: CLEANUP: this works around missing type parameter replacements
   * or re-replacements, cotype type par vs. type par of origin
   *
   * @param backingFeature
   * @return
   */
  private AbstractFeature normalizeCoTypeTypeParameter(AbstractFeature backingFeature)
  {
    return backingFeature.isTypeParameter()
      ? backingFeature.cotypeOriginGeneric()
      : backingFeature;
  }


  /**
   * Id to differentiate artificial types.
   */
  int artificialBuiltInID()
  {
    return 0;
  }


  /**
   * Recursively replace this type by the result of {@code replacement} if
   * {@code condition} holds for this type.  Otherwise, apply the same
   * replacement to this type's generics and outer type.
   *
   * @param condition the condition a type needs to fulfil to be replaced
   *
   * @param replacement the function that provides the replacement type
   *
   * @return the resulting type.
   */
  private AbstractType replaceType(Predicate<AbstractType> condition,
                                   Function<AbstractType, AbstractType> replacement)
  {
    return condition.test(this)
      ? replacement.apply(this)
      : applyToGenericsAndOuter(t -> t.replaceType(condition, replacement));
  }


  /**
   * This must be called on a call result type to replace {@code this.type} used in
   * the result type by the actual type dictated by the target of the call
   *
   * example:
   *
   *   a is
   *
   *     l list a.this.type is [a.this].as_list
   *
   *   b : a is
   *
   *   say (type_of a.l)    # should print {@code list a}
   *   say (type_of b.l)    # should print {@code list b}
   *
   * @param tt the type feature we are calling ({@code list a.this.type} in the example)
   * above).
   *
   * @param foundRef a consumer that will be called for all the this-types found
   * together with the ref type they are replaced with.  May be null.  This will
   * be used to check for AstErrors.illegalOuterRefTypeInCall.
   *
   * @param context the source code context where this Type is used
   *
   * @return the actual type, i.e.{@code list a} or {@code list b} in the example above.
   */
  AbstractType replace_this_type_by_actual_outer(AbstractType tt,
                                                 BiConsumer<AbstractType, AbstractType> foundRef,
                                                 Context context)
  {
    if (PRECONDITIONS) require
      (tt != null,
       context != null);

    var result = this;
    do
      {
        var target_type = tt;
        result = result.replaceType
          (t ->
              // we have a type parameter TT.THIS#TYPE, which is equal to TT
              t.isRelayType() && target_type.isParametricType()
              ||
              // we have abc.this.type with tt inheriting from abc, so use tt
              t.isThisType() && (!target_type.isParametricType() && target_type.feature().inheritsFrom(t.feature())
                              ||
                              // we have a,b,c.this.type and tt is type parameter with constraint x.y.z: So replace it if
                              // any of `a.b.c`, `a.b`, or `a` inherits from this. During monomorphization, when the type
                              // parameter will be replaced, we will find that actual outer type that fits here.
                              //
                              // NYI: CLEANUP: instead of returning `tt` here, we might create a new type that refers to the n`th outer type
                              // of the actual type parameter, i.e., `Outer(1,tt)` in case `a.b` inherits from this, and `Outer(2,tt)` and in
                              // case `a` inherits from this.
                              target_type.isParametricType() && target_type.typeParameter().constraint(context).whichOuterInheritsFrom(t.feature()) >= 0
                              ),
           t ->
           {
             if (foundRef != null && target_type.isRef())
               {
                 foundRef.accept(t, target_type);
               }
             return target_type;
           });
        tt = tt.isPlainType() ? tt.outer() : null;
      }
    while (tt != null);
    return result;
  }


  /**
   * For checking if a type constraint or any of the outer types of the
   * constraint corresponds to a {@code this} type.
   *
   * This is used in a call {@code E.x} were {@code E} has a constraint {@code E : a.b.c} and {@code x}
   * has a result type {@code a.b.c.this.p},  {@code a.b.this.q}, or {@code a.this.r} to replace the
   * {@code this} type by the type parameter {@code E.p}, outer type {@code E.outer(1).q}, or the outer
   * outer type {@code E.outer(2).r}, etc., respectively.
   *
   * @param f the feature this might be inheriting from (or from f.outer()...).
   *
   * @return the outer level that inherits from f, i.e.,
   *         <ul>
   *           <li>-1 if no inheritance from {@code f} was found,</li>
   *           <li> 0 if this type's feature inherits from f,</li>
   *           <li> 1 if the next outer feature inherits from {@code f}, etc.</li>
   *         </ul>
   */
  int whichOuterInheritsFrom(AbstractFeature f)
  {
    if (PRECONDITIONS) require
      (!isParametricType());

    var result = 0;
    var tf = feature();
    while (tf != null && !tf.inheritsFrom(f))
      {
        tf = tf.outer();
        result++;
      }

    return tf != null ? result : -1;
  }


  /**
   *
   * @param tt the type feature we are calling
   *
   * @param foundRef a consumer that will be called for all the this-types found
   * together with the ref type they are replaced with.  May be null.
   */
  private AbstractType replace_this_type_by_actual_outer_locally(AbstractType tt,
                                                        BiConsumer<AbstractType, AbstractType> foundRef)
  {
    if (PRECONDITIONS) require
      (tt.isPlainType());

    return switch (kind())
      {
      case ParametricType -> this;
      case RefType, ValueType -> applyToGenericsAndOuter(g -> g.replace_this_type_by_actual_outer_locally(tt, foundRef));
      case ThisType ->
        {
          var result = this;
          // we have abc.this with tt == abc, so use tt
          if (tt.feature() == feature())
            {
              if (foundRef != null && tt.isRef())
                {
                  foundRef.accept(this, tt);
                }
              result = tt;
            }
          yield result;
        }
      };
  }


  /**
   * Check this and, recursively, all types contained in this' type parameters
   * and outer types if isRelayType() is true and the surrounding
   * type feature equals cotype.  Replace all matches by cotype's self
   * type.
   *
   * As an examples, in the code
   *
   *   f is
   *     fixed type.x option f.this.type is abstract
   *
   * when called on the result type of {@code f.type.x} argument {@code f.type}, this will
   * result in {@code option f}.
   *
   * @param cotype the type feature whose this.type we are replacing
   */
  public AbstractType replace_relay_type_in_cotype(AbstractFeature cotype)
  {
    return replaceType(t -> t.isRelayType() && cotype == t.typeParameter().outer(),
                       t -> cotype.cotypeOrigin().selfTypeInCoType());
  }


  /**
   * Check this and, recursively, all types contained in this' type parameters
   * and outer types if {@code this.isThisType && this.feature() == parent} is
   * true.  Replace all matches by the {@code heir.thisType()}.
   *
   * As an examples, in the code
   *
   *   f is
   *     x option f.this.type is ...
   *
   *   g : f is
   *     redef x option g.this.type is ...
   *
   * the result type of the inherited {@code f.x} is converted from {@code f.this.type} to
   * {@code g.this.type?} when checking types for the redefinition {@code g.x}.
   *
   * @param parent the parent feature we are inheriting {@code this} type from.
   *
   * @param heir the redefining feature
   *
   * @param foundRef a consumer that will be called for all the this-types found
   * together with the ref type they are replaced with.  May be null.  This will
   * be used to check for AstErrors.illegalOuterRefTypeInCall.
   */
  public AbstractType replace_this_type(AbstractFeature parent, AbstractFeature heir, BiConsumer<AbstractType, AbstractType> foundRef)
  {
    if (PRECONDITIONS) require
      (parent == Types.f_ERROR || heir == Types.f_ERROR || heir.inheritsFrom(parent));

    return replaceType
      (t -> t.isThisType() && t.feature() == parent,
       t ->
       {
         var tt = heir.thisType();
         if (foundRef != null && tt.feature().isRef())
           {
             foundRef.accept(t, tt);
           }
         return tt;
       });
  }


  /**
   * replace {@code x.this} types along inheritance chain from {@code declF} to {@code heir}.
   *
   * find outer that inherits this clazz, e.g.
   *
   *   x.me x.this => ...
   *   y : x is
   *     _ := y.me
   *
   * a the call {@code y.me}, type {@code x.this} is declared in {@code x} ({@code declF}) and used in
   * {@code y} ({@code heir}), the type will be replaced by {@code y.this}.
   *
   * @param declF the parent feature that contains the inherited feature where
   * this type is used
   *
   * @param heir the child feature that inherits from {@code declF} and uses this type
   * in the new context
   *
   * @param foundRef a consumer that will be called for all the this-types found
   * together with the ref type they are replaced with.  May be null.  This will
   * be used to check for AstErrors.illegalOuterRefTypeInCall.
   *
   * @return the inherited type.
   */
  public AbstractType replace_inherited_this_type(AbstractFeature declF, AbstractFeature heir, BiConsumer<AbstractType, AbstractType> foundRef)
  {
    if (PRECONDITIONS) require
      (Errors.any() || declF == Types.f_ERROR || heir == Types.f_ERROR || heir.inheritsFrom(declF));

    var t = this;
    var inh = heir.tryFindInheritanceChain(declF);
    if (CHECKS) check
      (Errors.any() || inh != null);
    if (inh != null)
      {
        for (AbstractCall c : inh)
          {
            var parent = c.calledFeature();
            t = t.replace_this_type(parent, heir, foundRef);
          }
      }
    return t;
  }



  /**
   * For a given type t, get the type of t's type feature. E.g., for t==string,
   * this will return the type of string.type.
   *
   * @return the type of t's type.
   */
  public AbstractType cotypeType()
  {
    if (PRECONDITIONS) require
      (!isParametricType(),
       feature().state().atLeast(State.RESOLVED));

    return cotypeType(null);
  }


  /**
   * For a given type t, get the type of t's type feature. E.g., for t==string,
   * this will return the type of string.type, which is 'string.#type string'
   *
   * @param res Resolution instance used to resolve the type feature that might
   * need to be created.
   *
   * @return the type of t's type.
   */
  AbstractType cotypeType(Resolution res)
  {
    if (PRECONDITIONS) require
      (res != null || feature().state().atLeast(State.RESOLVED));

    AbstractType result = null;
    var fot = backingFeature();
    if (fot.isUniverse() || this == Types.t_ERROR || fot.isCotype() || isParametricType())
      {
        result = this;
      }
    else
      {
        var g = new List<AbstractType>(
            // RELAY#TYPE
            this,
            // all other generics
            actualGenerics()
          );

        var tf = res != null ? res.cotype(fot) : fot.cotype();
        if (CHECKS) check
          (tf != null);
        result = ResolvedNormalType.create(g,
                                           outerCotypeType(res),
                                           tf);
      }
    return result;
  }


  /**
   * Create cotypeType of the outer of this type.
   * In case this is a this-type, the cotypeType of the features outer.
   *
   * @param res Resolution instance used to resolve the type feature that might
   * need to be created.
   */
  private AbstractType outerCotypeType(Resolution res)
  {
    return isThisType()
      ? feature().outer().selfType().cotypeType(res)
      : outer().cotypeType(res);
  }


  /**
   * This should be called on a formal argument in call with given {@code target}.  If
   * {@code target} is a type parameter and the formal argument type {@code this} depends on
   * a type features {@code this.type}, then replace {@code this.type} by the type parameter
   * {@code target}.
   *
   * example:
   *
   *   equatable is
   *
   *     type.equality(a, b equatable.this.type) bool is abstract
   *
   *   equals(T : equatable, x, y T) => T.equality x y
   *
   * For the call {@code T.equality x y} this will be called on the formal argument
   * type for {@code a} (and {@code b}).
   *
   * The type of the formal arguments {@code a} and {@code b} is {@code equatable.this.type},
   * which was replaced by the implicit first generic argument of
   * {@code equatable.type}.  This method will replaced it by {@code T} in the call
   * {@code T.equality x y}, such that actual arguments of the same type are
   * assignment compatible to it.
   *
   * @param tf the type feature we are calling ({@code equatable.type} in the example
   * above).
   *
   * @param tpt the type parameters type that is the target of the call ({@code T} in the example above).
   */
  AbstractType replace_type_parameter_used_for_relay_type_in_cotype(AbstractFeature tf, AbstractType tpt)
  {
    if (PRECONDITIONS) require
      (tpt.isParametricType());

    // a call of the form `T.f x` where `f` is declared as
    // `abc.type.f(arg abc.this.type)`, so replace
    // `abc.this.type` by `T`.
    return replaceType(t -> t.isParametricType() &&
                            tf.isCotype() &&
                            t.typeParameter() == tf.arguments().get(0),
                       t -> tpt);
  }


  /**
   * For any type parameter g used in this, in cases these are type parameters
   * of the origin of a type feature o, where o is f or an outer feature of f,
   * replace g by the corresponding type parameter of o.
   *
   * This is used to infer type parameter for a call to a feature declared in a
   * type feature where the actual arguments are instances of the original
   * (non-type) feature.
   *
   * @param f the outer feature this type is used in.
   */
  public AbstractType replace_type_parameters_of_cotype_origin(AbstractFeature f)
  {
    var t = this;
    if (!f.isUniverse() && f != Types.f_ERROR)
      {
        t = t.replace_type_parameters_of_cotype_origin(f.outer());
        if (f.isCotype())
          {
            t = t.replace_type_parameter_of_type_origin(f);
          }
      }
    return t;
  }


  /**
   * Helper for replace_type_parameters_of_cotype_origin working on a
   * given outer type feature.
   *
   * @param outerCotype one outer type feature this is used in.
   */
  private AbstractType replace_type_parameter_of_type_origin(AbstractFeature outerCotype)
  {
    if (PRECONDITIONS) require
      (outerCotype.isCotype());

    return replaceType(t -> t.isParametricType() &&
                            t.typeParameter().outer() == outerCotype.cotypeOrigin(),
                       t -> outerCotype.typeArguments()
                             .get(t.typeParameter().typeParameterIndex() + 1)
                             .asParametricType());
  }


  /**
   * Apply given function to generics and outer types in this type
   * to create a new type.
   *
   * @param f function to apply to generics and outer types
   *
   * @return in case f resulted in any changes, a new type with generics and
   * outer types replaced by the corresponding results of f.apply.  this in case
   * the were no changes.
   */
  public AbstractType applyToGenericsAndOuter(java.util.function.Function<AbstractType, AbstractType> f)
  {
    var result = this;
    if (isPlainType())
      {
        var g = generics();
        var ng = g.map(f);
        var o = outer();
        var no = o != null ? f.apply(o) : null;
        if (ng != g || no != o)
          {
            result = replaceGenericsAndOuter(ng, no);
          }
      }
    return result;
  }


  /**
   * For a feature {@code f(A, B type)} the corresponding type feature has an implicit
   * RELAY#TYPE type parameter: {@code f.type(RELAY#TYPE, A, B type)}.
   *
   * This checks if this type is this implicit type parameter.
   */
  boolean isRelayType()
  {
    return isParametricType()
      && typeParameter().state().atLeast(State.FINDING_DECLARATIONS)
      && typeParameter().outer().isCotype()
      && typeParameter().typeParameterIndex() == 0;
  }



  /**
   * if {@code isRelayType()}, return the corresponding {@code thisType}. E.g., for
   *
   *     a : choice bool i64 is
   *       type.answer a.this => 42
   *
   * the result type of {@code a.type.answer} is a relay type, and the corresponding {@code thisType} is
   * `a.this`.
   *
   * @return the corresponding {@code thisType} iff {@code isRelayType()}, otherwise {@code this}.
   */
  public AbstractType relayTypeAsThisType()
  {
    return isRelayType() ? typeParameter().outer().cotypeOrigin().thisType()
                         : this;
  }


  /**
   * Check if for this or any type parameters of this, isThisType is true.  This
   * must not be the case for any clazzes in FUIR since clazzes require concrete
   * types.
   *
   * @return true if a {@code this.type} was found
   */
  public boolean containsThisType()
  {
    return
      isThisType() ||
      !isParametricType() && (generics().stream().anyMatch(g -> g.containsThisType()) ||
                               outer() != null && outer().containsThisType());
  }



  /**
   * For a normal type, this is the list of the unresolved version of actual
   * type parameters given to the type, as far as they are available. They are
   * not available, e.g., when the type was inferred or was loaded from a module
   * file.  The list might be shorter than generics().
   */
  List<HasSourcePosition> originalGenericsPos()
  {
    return (generics().stream().anyMatch(x -> x instanceof HasSourcePosition))
      ? generics().map2(x -> x instanceof HasSourcePosition p ? p : null)
      : HasSourcePosition.NONE;
  }


  /**
   * Helper function for toString
   */
  private String featureName(boolean humanReadable)
  {
    var f = feature();
    var cotypeType = f.isCotype();
    if (cotypeType)
      {
        f = f.cotypeOrigin();
      }
    var fn = f.featureName();
    // for a feature that does not define a type itself, the name is not
    // unique due to overloading with different argument counts. So we add
    // the argument count to get a unique name.
    var fname = (humanReadable ? f.baseNameHuman() : f.baseName())
      +  (f.definesType() || fn.argCount() == 0 || fn.isInternal() || humanReadable
            ? ""
            : FuzionConstants.INTERNAL_NAME_SYMBOL + fn.argCount());

    // NYI: would be good if postFeatures could be identified not be string comparison, but with something like
    // `f.isPostFeature()`. Note that this would need to be saved in .fum file as well!
    ///
    return fname.startsWith(FuzionConstants.POSTCONDITION_FEATURE_PREFIX)
      ? fname.substring(FuzionConstants.POSTCONDITION_FEATURE_PREFIX.length(),
                                fname.lastIndexOf("_")) +
          ".postcondition"
      : fname;
  }


  /**
   * Get a String representation of this Type.
   *
   * Note that this does not work for instances of Type before they were
   * resolved.  Use toString() for creating strings early in the front end
   * phase.
   */
  public String toString(boolean humanReadable)
  {
    String result = switch (kind())
      {
        case ParametricType:
          {
            var tp = typeParameter();
            yield tp.isRelayTypeParameter() && tp.state().atLeast(State.RESOLVED_DECLARATIONS)
              ? tp.constraint().feature().thisType().toString(humanReadable)
              : (humanReadable ? tp.baseNameHuman() : tp.baseName());
          }
        case ThisType:
          {
            yield feature().qualifiedName(humanReadable) + ".this" + (feature().isCotype() ? ".type" : "");
          }
        case RefType, ValueType:
          {
            var res = outerToString(humanReadable)
                  + (isRef() != feature().isRef() ? (isRef() ? "ref " : "value ") : "")
                  + featureName(humanReadable)
                  + (feature().isCotype() ? ".type" : "")
                  + (feature().definesType() || feature().arguments().isEmpty() || feature().featureName().isInternal() || !humanReadable
                       ? ""
                       : FuzionConstants.INTERNAL_NAME_SYMBOL + feature().arguments().size());
            // skip first generic 'RELAY#TYPE' for types of type features.
            for (var g : generics().drop(feature().isCotype() ? 1 : 0))
              {
                res = res + " " + g.toStringWrapped(humanReadable);
              }
            yield res;
          }
      };

    return result;
  }


  /**
   * create String representation of the outer of this type
   */
  protected String outerToString(boolean humanReadable)
  {
    var o = outer();
    return o != null && (o.isParametricType() || !o.feature().isUniverse())
        ? o.toStringWrapped(humanReadable) + "."
        : "";
  }


  /**
   * Get a String representation of this Type.
   */
  @Override
  public String toString()
  {
    return toString(false);
  }


  /**
   * wrap the result of toString in parentheses if necessary
   */
  public String toStringWrapped()
  {
    return StringHelpers.wrapInParentheses(toString());
  }


  /**
   * wrap the result of toString in parentheses if necessary
   */
  public String toStringWrapped(boolean humanReadable)
  {
    return StringHelpers.wrapInParentheses(toString(humanReadable));
  }


  /**
   * Check if constraints on type parameters of this type are satisfied.
   *
   * @return itself on success or t_ERROR if constraints are not met and an
   * error was produced
   *
   * @param context the source code context where this Type is used
   */
  AbstractType checkConstraints(Context context)
  {
    var result = this;
    if (isPlainType())
      {
        if (!checkActualTypePars(context, feature(), generics(), originalGenericsPos(), feature().pos(), x->x))
          {
            result = Types.t_ERROR;
          }
      }
    return result;
  }


  /**
   * Check that given actuals match formal type parameter constraints of given
   * feature.
   *
   * @param context the source code context where this Type is used
   *
   * @param af the feature whose formal type parameters we are checking against
   *
   * @param actuals the actual type parameters
   *
   * @param actualPos the position of the actual arguments or unresolved types that `actuals` came
   * from, either directly or via type inference.  Used to display source code position for inferred
   * type, e.g. for `option _ "bla"`, this will give the position of `"bla"`.  May be null or
   * contain null for unknown positions.
   *
   * @param pos source position of the call or feature we are checking, for error messages. For
   * `option T v`, this will give the position of `option`.
   *
   * @param adjustConstraint for adjusting a constraint to the call whose generics we are checking,
   * null if not checking generics of a call.
   *
   * @return true iff check was ok, false iff an error was found and reported
   */
  static boolean checkActualTypePars(Context context,
                                     AbstractFeature af,
                                     List<AbstractType> actuals,
                                     List<HasSourcePosition> actualPositions,
                                     SourcePosition pos,
                                     Function<AbstractType, AbstractType> adjustConstraint)
  {
    if (PRECONDITIONS) require
      (context          != null,
       af               != null,
       actuals          != null,
       actualPositions  != null,
       pos              != null,
       adjustConstraint != null);

    var result = true;
    var ai = 0;  // index in actuals
    for (var tp : af.typeArguments())
      {
        var c = adjustConstraint.apply(tp.constraint(context));
        var ai0 = ai;
        while ((ai0==ai || tp.isOpenTypeParameter()) && ai < actuals.size())  // run repeatedly for openTypesParameter
          {
            var a = actuals.get(ai);
            var ap = actualPositions.size() > ai ? actualPositions.get(ai) : null;
            result = a.checkActualTypePar(context, tp,
                                          ap != null ? ap.pos() : pos,
                                          c) && result;
            ai++;
          }
      }
    return result;
  }


  /**
   * Check that this matches the formal type parameter constraints of given feature.
   *
   * @param context the source code context where this Type is used
   *
   * @param tp the formal type parameter to check against
   *
   * @param pos the position of the actual argument or unresolved type that `actual` came from or,
   * if not available, source position of the call we are checking. Never null.
   *
   * @param constraint the constraint on the type parameter
   *
   * @return true iff check was ok, false iff an error was found and reported
   */
  private boolean checkActualTypePar(Context context,
                                     AbstractFeature tp,
                                     SourcePosition pos,
                                     AbstractType constraint)
  {
    if (PRECONDITIONS) require
      (context != null,
       tp != null,
       pos != null,
       constraint != null);

    var result = true;
    if (!isArtificialType() &&
        !constraint.isParametricType() && // See AstErrors.constraintMustNotBeParametricType,
                                          // will be checked in SourceModule.checkTypes(Feature)
        !tp.isRelayTypeParameter() &&
        !constraint.constraintSatisfiedBy(context, this, null)
       )
      {
        var assignableTo = new TreeSet<AbstractType>();
        var ignore = constraint.constraintSatisfiedBy(context, this, assignableTo);
        AstErrors.incompatibleActualGeneric(pos, tp, constraint, this, assignableTo);
        result = false;
      }
    return result;
  }


  /**
   * Create a clone of this Type that uses originalOuterFeature as context to
   * look up features the type is built from.  Generics will be looked up in the
   * current context.
   *
   * This is used for type features that use types from the original feature,
   * but needs to replace generics by the type feature's generics.
   *
   * @param originalOuterFeature the original feature, which is not a type
   * feature.
   */
  AbstractType clone(AbstractFeature originalOuterFeature)
  {
    return this;
  }


  /**
   * @param v
   *
   * @return this type and any of its generics that have more restrictive visibility than {@code v}.
   */
  public Set<AbstractFeature> moreRestrictiveVisibility(Visi v)
  {
    if (PRECONDITIONS) require
      (!v.definesTypeVisibility());

    if (_usedFeatures == null)
      {
        _usedFeatures = new TreeSet<AbstractFeature>();
        usedFeatures(_usedFeatures);
      }

    return _usedFeatures
      .stream()
      .filter(af -> af.visibility().typeVisibility().ordinal() < v.ordinal())
      .collect(Collectors.toSet());
  }


  /**
   * Flatten this type.
   *
   * If this is a - possibly nested - choice return
   *   all choice generics
   *
   * else this returns a Stream of itself.
   */
  Stream<AbstractType> choices(Context context)
  {
    return isChoice()
      ? choiceGenerics(context)
        .stream()
        .flatMap(cg -> cg.choices(context))
      : Stream.of(this);
  }


  /**
   * Return constraint if type is a generic, unmodified type otherwise
   *
   * @return constraint for generics, unmodified type otherwise
   */
  public AbstractType selfOrConstraint()
  {
    return selfOrConstraint(Context.NONE);
  }


  /**
   * Return constraint if type is a generic, unmodified type otherwise
   * @param context the context
   * @return constraint for generics, unmodified type otherwise
   */
  AbstractType selfOrConstraint(Context context)
  {
    var result = isParametricType() ? typeParameter().constraint(context) : this;
    return result.isParametricType()
      ? result.selfOrConstraint(context)
      : result;
  }


  /**
   * Return constraint if type is a generic, unmodified type otherwise
   * @param res the resolution
   * @param context the context
   * @return constraint for generics, unmodified type otherwise
   */
  AbstractType selfOrConstraint(Resolution res, Context context)
  {
    var result = isParametricType() ? typeParameter().constraint(res, context) : this;
    return result.isParametricType()
      ? result.selfOrConstraint(res, context)
      : result;
  }


  /**
   * traverse a resolved type collecting all features this type uses.
   *
   * @param s the features that have already been found
   */
  void usedFeatures(Set<AbstractFeature> s)
  {

  }


  /**
   * Is this is an incomplete type,
   * a resolve type where generics sizes do not match, yet.
   */
  public boolean isIncompleteType()
  {
    return this instanceof IncompleteType;
  }


  /**
   * call Consumer c for self, outers and generics.
   *
   * @param c
   */
  public void selfOuterAndGenerics(Consumer<AbstractType> c)
  {
    c.accept(this);
    if (isPlainType())
      {
        generics().forEach(c);
        if (outer() != null)
          {
            outer().selfOuterAndGenerics(c);
          }
      }
  }


  /**
   * Check that concrete types are used in fixed features
   * not the this-type variants.
   *
   * @param ff the fixed feature
   *
   * @param a the feature whose result type we are checking
   */
  void checkForNoneConcreteTypeInFixed(Feature ff, AbstractFeature a)
  {
    if (PRECONDITIONS) require
      (ff.isFixed());

    selfOuterAndGenerics(t -> {
      if (t.isThisType()&& t.feature() == ff.outer())
        {
          AstErrors.useConcreteTypeInFixed(a, t);
          setContractFeaturesImplEmpty(ff);
        }
    });
  }


  /**
   * set implementations of contract features to empty
   * to avoid checking those.
   */
  private void setContractFeaturesImplEmpty(Feature ff)
  {
    if (PRECONDITIONS) require
      (Errors.any());

    var emptyImpl = new Impl(
      SourcePosition.builtIn,
      new Block(new List<Expr>()),
      Impl.Kind.Routine);
    if (ff._preFeature != null) { ff._preFeature.setImpl(emptyImpl); }
    if (ff._preBoolFeature != null) { ff._preBoolFeature.setImpl(emptyImpl); }
    if (ff._preAndCallFeature != null) { ff._preAndCallFeature.setImpl(emptyImpl); }
    if (ff._postFeature != null) { ff._postFeature.setImpl(emptyImpl); }
  }


  /**
   * replace type parameters coming from postFeature.origin()
   * by type parameters of postFeature.
   */
  AbstractType replaceTypeParameters(Feature postFeature)
  {
    return replaceType(t -> t.isParametricType() &&
                            t.typeParameter().outer() == postFeature.origin(),
                       t -> postFeature.typeArguments()
                             .get(t.typeParameter().typeParameterIndex())
                             .asParametricType());
  }


  /**
   * Does this type refer to itself in the generics or its outer?
   * @return
   */
  public boolean isSelfRecursive()
  {
    return generics().stream().anyMatch(g -> g.isSelfRecursive(this))
      || outer() != null && outer().isSelfRecursive(this);
  }


  /**
   * Helper is isSelfRecursive
   *
   * @param t the type we are searching for that would signal self recursion
   */
  private boolean isSelfRecursive(AbstractType t)
  {
    var s = outer();
    return s != null && s.isEmbeddedIn(t)
      || generics().stream().anyMatch(g -> g.isSelfRecursive(t))
      || s != null && s.isSelfRecursive(t);
  }


  /**
   * Is this type embedded in t?
   *
   * @param t
   */
  private boolean isEmbeddedIn(AbstractType t)
  {
    var o = this;
    var t1 = t;

    while (o != null && t1 != null && o.feature() == t1.feature())
      {
        o = o.outer();
        t1 = t1.outer();
      }

    return o == null;
  }


  /**
   * Hand down the given type along the given inheritance chain and along all
   * inheritance chains of outer clazzes such that it has the actual type
   * parameters in this clazz.
   *
   * @param t the original type
   *
   * @param select in case t is an open generic, the variant of the actual type
   * that is to be chosen. NO_SELECT otherwise.
   *
   */
  public AbstractType handDownAndReplaceThisType(AbstractType t, int select, BiConsumer<AbstractType, AbstractType> foundRef, List<AbstractCall> inh)
  {
    if (PRECONDITIONS) require
      (t != null,
       Errors.any() || t != Types.t_ERROR,
       Errors.any() || (t.isOpenGeneric() == (select >= 0)));

    var t0 = handDown(t, select, foundRef, inh, feature().isField());
    // NYI: BUG: remove replaceThisType, should be done by handDown
    // but this types that refer to inheritance call targets are not
    // properly replaced yet as in e.g.
    //   o is
    //     a is
    //       (_ : i is).a
    //     i is
    //       a => say "a"
    //   b : o.a is
    //   ignore b
    return replaceThisType(t0);
  }


  /**
   * In given type t, replace occurrences of 'X.this.type' by the actual type
   * from this Clazz.
   *
   * @param t a type
   * @param inh
   */
  private AbstractType replaceThisType(AbstractType t)
  {
    return switch (t.kind())
      {
        case ParametricType -> t;
        case ThisType -> {
          var result = actualType(t);
          /**
           *  NYI: BUG: this logic is only a workaround, also this should be integrated into actualtype/replace_this_type_by_actual_outer IMHO?
           */
          yield switch (result.kind())
            {
              case ThisType ->
                {
                  var tt = this;
                  while (tt != null && !tt.feature().isCotype())
                    {
                      tt = tt.outer();
                    }
                  yield tt.generics().get(0).actualType(t);
                }
              default -> result;
          };
        }
        case RefType, ValueType -> t.applyToGenericsAndOuter(g -> replaceThisType(g));
      };
  }


  /**
   * recursively handdown {@code t} to outer clazzes starting at {@code this}.
   */
  private AbstractType handDown(AbstractType t, int select, BiConsumer<AbstractType, AbstractType> foundRef,
    List<AbstractCall> inh, boolean originClazzIsField)
  {
    // NYI: CLEANUP: ugly special handling.
    // outers of fields are currently normalized to be values
    // see: GeneratingFuir.newClazz
    // need to undo this here.
    var tt = isValue() && feature().isRef() && originClazzIsField
      ? asRef()
      : this;

    // NYI: UNDER DEVELOPMENT: this code needs documentation / motivation
    // particularly it is unclear to me how the order in which
    // we do these things affects t

    for (AbstractCall c : inh)
      {
        t = t.replace_inherited_this_type(c.calledFeature(), tt.feature(), foundRef);
      }
    var t1 = AbstractFeature.handDownThroughInheritsCalls(t, select, inh);
    var t2 = t1.applyTypePars(tt.feature(), tt.generics(), select);
    // NYI: CLEANUP: unclear why this is needed?
    var t3 = t2.replace_this_type_by_actual_outer_locally(tt, foundRef);
    return tt.outer() != null
      ? tt.outer().handDown(t3, select, foundRef, tt.outer().feature().findInheritanceChain(tt.feature().outer()), originClazzIsField)
      : t3;
  }



  /**
   * For an open generic type ft find the actual type parameters within this
   * type.  The resulting list could be empty.
   *
   * @param ft the type that is an open generic
   *
   * @param fouter the outer feature where ft is used. This might be an heir of
   * outer().feature() in case ft is the result type of an inherited feature.
   */
  public List<AbstractType> replaceOpen(AbstractType ft, AbstractFeature fouter)
  {
    if (PRECONDITIONS) require
      (Errors.any() || ft.isOpenGeneric());

    List<AbstractType> types;
    var inh = outer() == null ? null : outer().feature().tryFindInheritanceChain(fouter.outer());
    var declaredIn = ft.typeParameter().outer();
    if (inh != null &&
        inh.stream().anyMatch(c -> c.calledFeature() == declaredIn))
      {
        types = fouter.outer().handDown(new List<>(ft), outer().feature());
      }
    else if (feature() == declaredIn)
      {
        types = ft.typeParameter().replaceOpen(generics());
      }
    else if (outer() != null)
      {
        types = outer().replaceOpen(ft, fouter);
      }
    else
      {
        if (CHECKS) check
          (Errors.any());
        types = new List<>();
      }
    return types;
  }


  /**
   * Convert the given generics to the actual generics of this type.
   *
   * @param generics a list of generic arguments that might itself consist of
   * formal generics
   * @param inh
   *
   * @return The list of actual generics after replacing the generics of this
   * class or its outer types.
   */
  public List<AbstractType> actualGenerics(List<AbstractType> generics, List<AbstractCall> inh)
  {
    return replaceGenerics(AbstractFeature.handDownListThroughInheritsCalls(generics, inh))
      // Replace any {@code a.this.type} actual generics by the actual outer clazz:
      .map(t -> handDownAndReplaceThisType(t, NO_SELECT, null, inh));
  }


}

/* end of file */
