/*

This file is part of the Fuzion language implementation.

The Fuzion docs generator implementation is free software: you can redistribute it
and/or modify it under the terms of the GNU General Public License as published
by the Free Software Foundation, version 3 of the License.

The Fuzion docs generator implementation is distributed in the hope that it will be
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
 * Source of class Html
 *
 *---------------------------------------------------------------------*/

package dev.flang.tools.docs;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedList;
import java.util.Map;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import dev.flang.ast.AbstractFeature;
import dev.flang.ast.AbstractType;
import dev.flang.ast.Types;
import dev.flang.ast.Visi;
import dev.flang.fe.LibraryFeature;
import dev.flang.fe.LibraryModule;
import dev.flang.tools.FuzionHome;
import dev.flang.tools.Tool;
import dev.flang.util.ANY;
import dev.flang.util.Errors;
import dev.flang.util.FuzionConstants;
import dev.flang.util.List;


class Html extends ANY
{
  final DocsOptions config;

  /**
   * Features selected for documentation pages, mapped to the declared and
   * inherited members shown on each page, grouped by feature kind.
   */
  private final Map<AbstractFeature, Map<AbstractFeature.Kind,TreeSet<AbstractFeature>>> documentedFeatures;

  private final String navigationBareHTML;

  private final LibraryModule lm;

  private final List<LibraryModule> libModules;
  private final String searchVersion;

  /**
   * the constructor taking the options
   */
  public Html(DocsOptions config, Map<AbstractFeature, Map<AbstractFeature.Kind,TreeSet<AbstractFeature>>> documentedFeatures, AbstractFeature universe, LibraryModule lm, List<LibraryModule> libModules, String searchVersion)
  {
    this.config = config;
    this.documentedFeatures = documentedFeatures;
    this.lm = lm;
    this.libModules = libModules;
    this.searchVersion = searchVersion;

    // cache navigation if URLs absolute to webserver root are used
    navigationBareHTML = config.bare() ? navigation(universe, null) : null;
  }


  /*----------------------------  constants  ----------------------------*/

  private static final Pattern TEMPLATE_TOKEN = Pattern.compile("##([A-Za-z_0-9]+)##");

  static final String RUNCODE_BOX_HTML = """
    <div class="runcode-wrapper">
      <i class="far fa-spinner fa-spin"></i>
      <div class="mb-15 runcode">
        <div class="position-relative">
          <form id="##id##">
            <label for="##id##.code" class="visually-hidden">Code input</label>
            <textarea class="code-input" required="required" maxlength="4096"
                      id="##id##.code" name="code" rows="##rows##" spellcheck="false">##code##</textarea>
            <div class="position-absolute run-buttons">
              <input type="button" onclick="runit('##id##')" class="run-button" value="Run!" />
              <input type="button" onclick="runiteff('##id##')" class="run-button" value="Effects!" />
              <a href="/tutorial/effects.html"><i>What are effects?</i></a>
            </div>
          </form>
        </div>
        <div class="computer-output" id="##id##.result"></div>
      </div>
    </div>""";


  /*-----------------------------  private methods  -----------------------------*/

  /**
   * Replace ##name## placeholders in the original template only. Inserted values
   * are literal, even if they contain placeholders, dollar signs or backslashes.
   * Callers must escape values for their HTML context before substitution.
   *
   * @throws IllegalArgumentException when a replacement is missing or null
   */
  private static String fillTemplate(String template, Map<String, String> values)
  {
    var matcher = TEMPLATE_TOKEN.matcher(template);
    var result = new StringBuilder(template.length());
    var end = 0;
    while (matcher.find())
      {
        var name = matcher.group(1);
        var value = values.get(name);
        if (value == null)
          {
            throw new IllegalArgumentException("Missing template value: " + name);
          }
        result.append(template, end, matcher.start());
        result.append(value);
        end = matcher.end();
      }
    result.append(template, end, template.length());
    return result.toString();
  }



  /**
   * Does this feature have an arrow "=>" in it's signature, i.e. is a function or an intrinsic
   * @return true if the signature contains an arrow "=>"
   */
  private static boolean signatureWithArrow(AbstractFeature af)
  {
    return (af.isRoutine() && !af.isConstructor()) || af.isIntrinsic() || af.isAbstract() || af.isNative();
  }


  /**
   * Render the inheritance clause of a feature signature.
   */
  private String inherited(AbstractFeature af, AbstractFeature relativeTo)
  {
    if (signatureWithArrow(af)) // inheritance does not make sense for function features since no instance can be obtained
      {
        return "";
      }

    var parents = af.inherits()
      .stream()
      .filter(c -> canReference(c.calledFeature()))
      .map(c -> {
        var f = c.calledFeature();
        var typeArguments = c.actualTypeParameters().stream()
          .map(t -> htmlEncodeNbsp(t.toStringWrapped(true)))
          .collect(Collectors.joining(" "));
        var call = htmlEncodedBasename(f) + (typeArguments.isEmpty() ? "" : "&nbsp;" + typeArguments);
        return signatureMarkup("fd-type fd-inherited", call, featureRelativeURL(f, relativeTo));
      })
      .collect(Collectors.joining("<span class='mr-2'>,</span>"));
    return parents.isEmpty() ? "" : "<span class='fd-keyword mx-5'>:</span>" + parents;
  }


  /**
   * Render a model type with an ellipsis and documentation link when applicable.
   */
  private String anchorType(SignatureType type, AbstractFeature relativeTo)
  {
    var href = type.link() == null ? null : featureRelativeURL(type.link(), relativeTo);
    return signatureMarkup("fd-type",
      htmlEncodeNbsp(type.name()) + openTypeMarker(type.open()), href);
  }


  private static String openTypeMarker(boolean open)
  {
    return open ? "<span class='fd-keyword'>...</span>" : "";
  }


  /**
   * Wrap the supplied HTML in an {@code <a>} if {@code href} is non-null,
   * or in a {@code <span>} otherwise.
   */
  private static String signatureMarkup(String classes, String text, String href)
  {
    return href == null
      ? "<span class='" + classes + "'>" + text + "</span>"
      : "<a class='" + classes + "' href='" + href + "'>" + text + "</a>";
  }


  /**
   * anchor tags for feature
   * eg: <a>outer outer basename</a>.<a>outer basename</a>.<a>this basename</a>
   */
  private String anchorTags(AbstractFeature f)
  {
    return anchorTags0(f, f).collect(Collectors.joining("."));
  }

  private Stream<String> anchorTags0(AbstractFeature f, AbstractFeature relativeTo)
  {
    if (f.isUniverse())
      {
        return Stream.empty();
      }
    return Stream.concat(anchorTags0(f.outer(), relativeTo),
      Stream.of(typePrfx(f) + fillTemplate("<a class='fd-feature font-weight-600' href='##url##'>##name##</a>", Map.of(
        "url", featureRelativeURL(f, relativeTo),
        "name", htmlEncodedBasename(f)))));
  }


  /**
   * Return "type." prefix if af is a type feature.
   * @param af the feature to be checked
   * @return html for "type." prefix if type feature, empty string otherwise
   */
  private String typePrfx(AbstractFeature af)
  {
    return isTypeMember(af) ? "<span class=\"fd-keyword\">type</span>." : "";
  }

  private boolean isTypeMember(AbstractFeature af)
  {
    // NYI: BUG: does not show features that `Type` inherits but does not redefine as type features, see #3913
    return af.outer() != null && (af.outer().isCotype() || af.outer() == Types.resolved.f_Type) && !af.isCotype();
  }


  /**
   * summary for feature af
   * @param af
   * @return
   */
  private String summary(AbstractFeature af)
  {
    return summary(af, null);
  }

  /**
   * summary for feature af
   * @param af
   * @return
   */
  private String summary(AbstractFeature af, AbstractFeature outer)
  {
    AbstractFeature relativeTo = outer != null ? outer : af;

    return
      "<span class='fd-summary'>"
        + "<span class='overflow-wrap-break-word fz-code fd-signature'>"
          + signature(af, outer, relativeTo)
        + "</span>"
        + source(af)
      + "</span>";
  }


  /**
   * The signature of a feature, i.e. its name, arguments and result type.
   *
   * Features with arguments use a three column layout: the feature name
   * including the opening parenthesis, the arguments, and the closing
   * parenthesis followed by the result type. Features without arguments are
   * kept in a single line.
   *
   * @param af the feature whose signature is rendered
   * @param outer the feature in whose context af is used
   * @param relativeTo the feature to which links should be relative to
   * @return HTML for the feature signature
   */
  private String signature(AbstractFeature af, AbstractFeature outer, AbstractFeature relativeTo)
  {
    var model = signatureModel(af);
    var args = arguments(model, relativeTo);
    var tail =
      (model.ref() ? "<span class='fd-keyword'>&nbsp;ref</span>" : "")
      + (af.isTypeParameter() ? typeParameterConstraint(signatureParameter(af), relativeTo) : inherited(af, relativeTo))
      + switch (model.kind()) {
          case FUNCTION -> "<span class='fd-keyword'>" + htmlEncodeNbsp(" => ") + "</span>" + anchorType(model.result(), relativeTo);
          case CONSTRUCTOR -> "<span class='fd-keyword'>" + htmlEncodeNbsp(" is") + "</span>";
          case FIELD -> "&nbsp;" + anchorType(model.result(), relativeTo);
          case OTHER -> "";
        }
      + annotateUnitType(af)
      + annotateInherited(af, outer)
      + annotateRedef(af, outer)
      + annotateAbstract(af)
      + annotateContainsAbstract(af)
      + annotatePrivateConstructor(af)
      + annotateModule(af)
      + permalink(htmlID(af));

    if (args.isEmpty())
      {
        return anchor(af, relativeTo) + tail;
      }

    return "<span class='fd-signature-col1'>" + anchor(af, relativeTo) + "(" + "</span>"
      + "<span class='fd-signature-col2'>"
      + java.util.stream.IntStream.range(0, args.size())
        .mapToObj(i -> "<span class='fd-signature-arg'>" + args.get(i)
                       + (i < args.size() - 1 ? "," : "") + "</span>")
        .collect(Collectors.joining())
      + "</span>"
      + "<span class='fd-signature-col3'>)" + tail + "</span>";
  }


  private static String permalink(String id)
  {
    return "<a class='fd-anchor-sign mr-2' href='#" + id + "'>#</a>";
  }


  /**
   * Returns an HTML-formatted annotation for features the frontend knows
   * to be unit types
   *
   * This only works for features directly in universe, as all inner features have an outer reference
   *
   * @param af the feature to for which to create the annotation for
   * @return html to annotate a unit type feature
   */
  private String annotateUnitType(AbstractFeature af)
  {
    return af.isUnitTypeWithoutSideEffect()
      ? "<span class='fd-parent ml-10' title='This feature is guaranteed to be a unit type, "
        + "it does not have any internal state and might serve as a namespace.\n\n"
        + "Note that features without this annotation might still be unit types.'>[Unit Type]</span>" // NYI: replace title attribute with proper tooltip
      : "";
  }

  /**
   * Returns a html formatted annotation to indicate if a feature was declared or inherited
   * @param af the feature to for which to create the annotation for
   * @param outer the feature in whose context af is used
   * @return html to annotate an inherited feature
   */
  private String annotateInherited(AbstractFeature af, AbstractFeature outer)
  {
    // This annotation links to the declaring type, not to the inherited member.
    if (isDeclared(af, outer)
        || af.outer().isUniverse() // applicable universe features are not inherited
        || !canReference(af.outer()))
      {
        return ""; // not inherited, nothing to display
      }
    else
      {
        AbstractFeature relativeTo = outer != null ? outer : af;
        return fillTemplate("""
          <span class='fd-parent ml-10'>[Inherited from&nbsp; \
          <span class=fz-code><a class='' href='##url##'>##name##</a></span>]</span>""", Map.of(
          "url", featureRelativeURL(af.outer(), relativeTo),
          "name", htmlEncodedBasename(af.outer())));

      }
  }

  /**
   * Checks if feature af is declared in outer
   * @param af the feature for which to check the declaration context
   * @param outer the feature in whose context af is used
   * @return true if af is declared in outer or if either of them is declared in universe
   */
  private boolean isDeclared(AbstractFeature af, AbstractFeature outer)
  {
    return (af == null || outer == null || af.outer() == outer
               // type features have their own chain of parents internally, avoid annotation in this case
            || af.outer().baseNameHuman().equals(outer.baseNameHuman()));
  }


  /**
   * Returns a html formatted annotation to indicate if a feature redefines another feature
   * @param af the feature to for which to create the annotation for
   * @return html to annotate a redefined feature
   */
  private String annotateRedef(AbstractFeature af, AbstractFeature outer)
  {
    // don't mark inherited redefinitions as redefinitions when they are not redefined in the current feature
    if (!isDeclared(af, outer) )
      {
        return "";
      }

    var redefs = new TreeSet<>(af.redefines());

    // Public targets can be referenced even when their declaring type is private.
    redefs.removeIf(f -> !canReference(f));

    AbstractFeature relativeTo = outer != null ? outer : af;
    return redefs.isEmpty()
            ? ""
            : "<span class='fd-parent ml-10'>[Redefinition of&nbsp; <span class=fz-code>"
              + redefs.stream()
                      .map(f->relativeAnchor(f, relativeTo))
                      .collect(Collectors.joining(",&nbsp;")) + "</span>]</span>";
  }


  private String relativeAnchor(AbstractFeature f, AbstractFeature relativeTo)
  {
    return fillTemplate("<a href=\"##url##\">##name##</a>", Map.of(
      "url", featureRelativeURL(f, relativeTo),
      "name", htmlEncodedQualifiedName(f)));
  }

  /**
   * May this target be referenced in the selected documentation mode?
   * Check the target's own visibility, not its ordinary private enclosing
   * scopes. Internal implementations remain excluded in every mode.
   */
  private boolean canReference(AbstractFeature f)
  {
    var target = f.isCotype() ? f.cotypeOrigin() : f;
    return !Util.isInternalFeature(target)
      && (config.ignoreVisibility() || Util.isVisible(target));
  }


  /**
   * Returns a html formatted annotation to indicate if a feature is abstract
   * @param af the feature to for which to create the annotation for
   * @return html to annotate an abstract feature
   */
  private String annotateAbstract(AbstractFeature af)
  {
    return af.isAbstract()
             ? "<span class='fd-parent ml-10' title='An abstract feature is a feature declared using ⇒ abstract. " +
               "To be able to call it, it needs to be implemented (redefined) in an heir.'>[Abstract feature]</span>"
             : "";
  }


  /**
   * Returns a html formatted annotation to mark private constructors where only type is visible
   * @param af the feature to for which to create the annotation for
   * @return html to annotate a private constructor
   */
  private String annotatePrivateConstructor(AbstractFeature af)
  {
    return af.visibility().eraseTypeVisibility() != Visi.PUB && af.isConstructor()
             ? "<span class='fd-parent ml-10' title='This feature can not be called to construct a new instance of itself, " +
               "only the type it defines is visible.'>[Private constructor]</span>" // NYI: replace title attribute with proper tooltip
             : "";
  }


  /**
   * Returns a html formatted annotation to indicate if a feature contains inner or inherited features which are abstract
   * @param af the feature to for which to create the annotation for
   * @return html to annotate a feature containing abstract features
   */
  private String annotateContainsAbstract(AbstractFeature af)
  {
    var allInner = new List<AbstractFeature>();
    lm.forEachDeclaredOrInheritedFeature(af, f -> allInner.add(f));
    return allInner.stream()
        .filter(this::isVisible)
        .filter(f->f instanceof LibraryFeature lf && lm.sameOrDependent(lf._libModule))
        .anyMatch(f->f.isAbstract())
             ? "<span class='fd-parent ml-10' title='This feature contains inner or inherited features " +
               "which are abstract.'>[Contains abstract features]</span>" // NYI: replace title attribute with proper tooltip
             : "";
  }


  /**
   * Returns a html formatted annotation for features from modules other than base
   * @param af the feature to for which to create the annotation for
   * @return html to annotate a feature from other modules than base
   */
  private String annotateModule(AbstractFeature af)
  {
    var afModule = libModule(af);

    // don't add annotation for features of own module
    return afModule == lm ? "" : "<span class='fd-parent ml-10'>[Module " + afModule.name() + "]</span>";
  }

  private boolean isVisible(AbstractFeature af)
  {
    return af.visibility().typeVisibility() == Visi.PUB && !Util.isInternalFeature(af);
  }


  private String anchor(AbstractFeature af, AbstractFeature relativeTo) {
    var href = hasDocumentationPage(af) ? featureRelativeURL(af, lm, relativeTo) : null;
    return signatureMarkup("fd-feature font-weight-600 ml-2", typePrfx(af) + htmlEncodedBasename(af), href);
  }

  /**
   * Does this feature have a documentation page?
   * @param af the feature which should be checked
   * @return true iff the feature is selected for page generation
   */
  private boolean hasDocumentationPage(AbstractFeature af)
  {
    return documentedFeatures.containsKey(af);
  }


  /**
   * list of features that are redefined by feature af
   * @param af
   * @return list of redefined features, as HTML
   */
  private String redefines(AbstractFeature af, AbstractFeature relativeTo)
  {
    var entries = redefines0(af, relativeTo, new TreeSet<>());
    return entries.isEmpty() ? ""
      : "<p class='fd-redefines'>redefines:</p><ul>" + entries + "</ul>";
  }


  /**
   * Render list items for the features redefined by af.
   *
   * @param af
   * @param seen the features already rendered in this list
   * @return list of redefined features, wrapped in {@code <li>} and {@code <a>} HTML tags
   */
  private String redefines0(AbstractFeature af, AbstractFeature relativeTo, TreeSet<AbstractFeature> seen)
  {
    return af
      .redefines()
      .stream()
      .filter(this::canReference)
      .filter(seen::add)
      .map(f -> "<li>" + relativeAnchor(f, relativeTo) + "</li>"
        + redefines0(f, relativeTo, seen))
      .collect(Collectors.joining());
  }


  private record FeatureSection(String heading, String description, Collection<AbstractFeature> features, boolean filterAndSort) {}

  /**
   * Group the receiver's members for both page rendering and search. Applicable
   * universe functions are added separately by the page renderer: they must not
   * become inherited aliases.
   */
  private java.util.List<FeatureSection> innerSections(Map<AbstractFeature.Kind, TreeSet<AbstractFeature>> map, AbstractFeature outer)
  {
    // Type Parameters
    var typeParameters = new List<AbstractFeature>();
    typeParameters.addAll(map.getOrDefault(AbstractFeature.Kind.ExplicitTypeParameter, new TreeSet<AbstractFeature>()));
    typeParameters.addAll(map.getOrDefault(AbstractFeature.Kind.OpenTypeParameter, new TreeSet<AbstractFeature>()));
    typeParameters.addAll(outer.typeArguments());

    var explicitTypeParameters = typeParameters.stream()
                                               .filter(AbstractFeature::isExplicitTypeParameter)
                                               .collect(Collectors.toCollection(List::new));
    var openTypeParameters     = typeParameters.stream()
                                               .filter(AbstractFeature::isOpenTypeParameter)
                                               .collect(Collectors.toCollection(List::new));
    var freeTypeParameters     = typeParameters.stream()
                                               .filter(AbstractFeature::isFreeTypeParameter)
                                               .collect(Collectors.toCollection(List::new));

    // Fields
    var fields =  new List<AbstractFeature>();
    // it's not possible to get an instance of a function feature, so no fields can not be accessed from outside
    if (!signatureWithArrow(outer))
      {
        fields.addAll(map.getOrDefault(AbstractFeature.Kind.Field, new TreeSet<AbstractFeature>()));
      }

    // Value arguments of function features
    // List them independent of visibility, they can not be called,
    // but they might contain a comment which otherwise is not shown..
    var functionArguments = signatureWithArrow(outer)
                              ? outer.valueArguments().clone()
                              : new List<AbstractFeature>();


    // Constructors
    var allConstructors =  new TreeSet<AbstractFeature>();
    allConstructors.addAll(map.getOrDefault(AbstractFeature.Kind.Constructor, new TreeSet<AbstractFeature>()));
    allConstructors.addAll(map.getOrDefault(AbstractFeature.Kind.RefConstructor, new TreeSet<AbstractFeature>()));

    var normalConstructors = allConstructors.stream().filter(f->!f.isTypeFeature()).collect(Collectors.toCollection(TreeSet::new));
    var typeConstructors   = allConstructors.stream().filter(f->f.isTypeFeature()).collect(Collectors.toCollection(TreeSet::new));

    // Functions
    var allFunctions = new TreeSet<AbstractFeature>();
    // it's not possible to get an instance of a function feature, so no features can be called on it
    if (!signatureWithArrow(outer))
      {
        allFunctions.addAll(map.getOrDefault(AbstractFeature.Kind.Function, new TreeSet<AbstractFeature>()));
        allFunctions.addAll(map.getOrDefault(AbstractFeature.Kind.Abstract, new TreeSet<AbstractFeature>()));
        allFunctions.addAll(map.getOrDefault(AbstractFeature.Kind.Intrinsic, new TreeSet<AbstractFeature>()));
        allFunctions.addAll(map.getOrDefault(AbstractFeature.Kind.Native, new TreeSet<AbstractFeature>()));
      }

    var normalFunctions = allFunctions.stream().filter(f->!f.isTypeFeature()).collect(Collectors.toCollection(TreeSet::new));
    var typeFeatures    = allFunctions.stream().filter(f->f.isTypeFeature()).collect(Collectors.toCollection(TreeSet::new));

    // Choice Types
    var choices = map.getOrDefault(AbstractFeature.Kind.Choice, new TreeSet<AbstractFeature>());

    return java.util.List.of(
      new FeatureSection("Type Parameters",       null, explicitTypeParameters, false),
      new FeatureSection("Open Type Parameter",   null, openTypeParameters,     false),
      new FeatureSection("Free Type Parameters",  null, freeTypeParameters,     false),
      new FeatureSection("Arguments",             null, functionArguments,      false),
      new FeatureSection("Fields",                null, fields,                 false),
      new FeatureSection("Constructors",          null, normalConstructors,     true),
      new FeatureSection("Type Constructors",     null, typeConstructors,       true),
      new FeatureSection("Functions",             null, normalFunctions,        true),
      new FeatureSection("Type Features",         null, typeFeatures,           true),
      new FeatureSection("Choice Types",          null, choices,                true));
  }


  private Stream<AbstractFeature> sectionFeatures(FeatureSection section)
  {
    var features = section.features().stream();
    return section.filterAndSort()
      ? features.filter(af -> af instanceof LibraryFeature lf && lf.showInMod(lm))
          .sorted((a, b) -> a.baseName().compareToIgnoreCase(b.baseName()))
      : features;
  }


  /** Search only exposes inherited members that the receiver's list links to. */
  java.util.List<AbstractFeature> inheritedSearchFeatures(AbstractFeature outer)
  {
    return innerSections(documentedFeatures.get(outer), outer).stream()
      .flatMap(this::sectionFeatures)
      .filter(f -> hasDocumentationPage(f) && !isDeclared(f, outer))
      .distinct().toList();
  }


  String searchQualifiedName(AbstractFeature f, AbstractFeature outer)
  {
    return outer.qualifiedNameHuman() + "." + (isTypeMember(f) ? "type." : "") + f.baseNameHuman();
  }


  private String mainSection(Map<AbstractFeature.Kind, TreeSet<AbstractFeature>> map, AbstractFeature outer)
  {
    // Applicable universe features
    var univFuncDesc = "These are features in universe, that have an argument with a type constraint "
                      + "that matches this features type and can therefore be used with it.";

    var universeFunctions = new TreeSet<AbstractFeature>();

    if (!signatureWithArrow(outer) && !outer.isUniverse())
      {
        var allUniverseFeat = documentedFeatures.get(lm.universe());
        universeFunctions.addAll(allUniverseFeat.getOrDefault(AbstractFeature.Kind.Function, new TreeSet<AbstractFeature>()));
        universeFunctions.addAll(allUniverseFeat.getOrDefault(AbstractFeature.Kind.Abstract, new TreeSet<AbstractFeature>()));
        universeFunctions.addAll(allUniverseFeat.getOrDefault(AbstractFeature.Kind.Intrinsic, new TreeSet<AbstractFeature>()));
        universeFunctions.addAll(allUniverseFeat.getOrDefault(AbstractFeature.Kind.Native, new TreeSet<AbstractFeature>()));

        // only keep features that have a matching type parameter with a type other than Any
        universeFunctions.removeIf(
          af->af.typeArguments().isEmpty()
          || af.typeArguments().stream().noneMatch(typeParam->typeParam.constraint().compareTo(Types.resolved.t_Any ) != 0
                                                              && typeParam.constraint().constraintSatisfiedBy(outer.resultType())));
      }

    return Stream.concat(innerSections(map, outer).stream(),
        Stream.of(new FeatureSection("Applicable universe features", univFuncDesc, universeFunctions, true)))
      .map(section -> mainSection0(section, outer)).collect(Collectors.joining());
  }


  /**
   * The summaries and the comments of the features
   *
   * @param section the title, optional description, features and filtering policy
   * @param outer the outer feature of the features in the summary
   * @return
   */
  private String mainSection0(FeatureSection section, AbstractFeature outer)
  {
    var id = section.heading().replace(' ', '-');
    var heading = fillTemplate("""
      <h2 class="f-category" id="##id##">##heading####permalink##</h2>
      """, Map.of(
      "id", id,
      "heading", section.heading(),
      "permalink", permalink(id)));
    var description = section.description();
    description = description != null && !description.isEmpty() ? "<div>" + description + "</div>\n" : "";
    var content = sectionFeatures(section).map(af ->
      fillTemplate("""
        <details id='##id##' ##attributes##>
          <summary>##summary##</summary>
          ##comment##
          ##redefines##
        </details>
        """, Map.of(
        "id", htmlID(af),
        // NYI: UNDER DEVELOPMENT: rename fd-private?
        "attributes", (config.ignoreVisibility() && !Util.isVisible(af)) ? "class='fd-private cursor-pointer' hidden" : "class='cursor-pointer'",
        "summary", summary(af, outer),
        "comment", wrapIfPresent("fd-comment", commentHtml(af, outer, false)),
        "redefines", redefines(af, (outer != null ? outer : af))))
    )
    .collect(Collectors.joining(System.lineSeparator()));

    return content.equals("") ? "" : heading + description + content;
  }


  /**
   * the heading section for feature
   * @param f
   * @return
   */
  private String headingSection(AbstractFeature f)
  {
    return fillTemplate("""
      <h1 hidden>##title##</h1>
      <h1>##heading##</h1>
      ##summary##
      ##comment##
      ##contract##
      ##redefines##
      """, Map.of(
      "title",     f.isUniverse() ? lm.name() : htmlEncodedBasename(f), // short version of title for nav-title
      "heading",   f.isUniverse() ? """
        API-Documentation: module \
        <code class="fd-module-name">""" + lm.name() + "</code>"
        : anchorTags(f),
      "summary",   f.isUniverse() ? "" : wrapIfPresent("heading-summary", summary(f)),
      "comment",   wrapIfPresent("fd-comment", commentHtml(f, f, false)),
      "contract",  wrapIfPresent("fd-contract", contractOf(f)),
      "redefines", redefines(f, f)));
  }


  /**
   * Wrap the HTML in a div with the given CSS class, or return an empty
   * string if the content is blank.
   */
  private static String wrapIfPresent(String cssClass, String content)
  {
    return content.isBlank() ? "" : "<div class='" + cssClass + "'>" + content + "</div>";
  }


  /**
   * The features pre- and postconditions in HTML
   *
   * @param af the feature for which to generate the HTML
   * @return HTML showing the feature pre- and postconditions
   */
  private String contractOf(AbstractFeature af)
  {
    return contractFeatureSrc("Precondition" , "pre" , af, f->f.preFeature()) +
           contractFeatureSrc("Postcondition", "post", af, f->f.postFeature());
  }


  /**
   * Generate HTML for one type of a features contract, e.g. precondition
   *
   * @param contractType what the contract is called, e.g. "Precondition"
   * @param af the feature for which to generate the HTML for
   * @param contractFeature the function to obtain the contract feature from feature af
   * @return HTML sowing the specified contract of the feature
   */
  private String contractFeatureSrc(String contractType, String keyword, AbstractFeature af, Function<AbstractFeature, AbstractFeature> contractFeature)
  {
    record Tuple(AbstractFeature fst, AbstractFeature snd) {}

    // first tuple element is the feature from which the contract was inherited, second is the contract itself
    var res = Stream.concat(Stream.of(new Tuple(null, contractFeature.apply(af))),
                            af.redefinesFull().stream()
                              .filter(f -> !Util.isInternalFeature(f))
                              .map(f -> new Tuple(f, contractFeature.apply(f))))
      .filter(t->t.snd != null && startsWithKeyword(keyword, t.snd.sourceText()))
      // Keep applicable contracts even when their origins cannot be referenced.
      .map(t->(t.fst != null && canReference(t.fst)
                 ? "<p class='fd-contract-origin'>Inherited from <span class='fd-fname'>"
                   + relativeAnchor(t.fst, af) + "</span></p>" : "")
                 + "<pre class='fz-code'><code>" + escapePreformattedText(contractSrc(t.snd))
                 + "</code></pre>")
      .collect(Collectors.joining());

    return res.isBlank() ? "" : fillTemplate("""
      <details class="cursor-pointer" open>
        <summary class="fd-contract-title">##title##</summary>
        ##content##
      </details>
      """, Map.of(
      "title", contractType,
      "content", res));
  }

  /**
   * Does text start with keyword, ignoring whitespaces at the beginning
   *
   * NYI: OPTIMIZATION: This is a poor way to determine if a feature with a pre-/postcondition defines one itself or only
   *                    inherits one. If a precondition is inherited but not defined {@code .preFeature().sourceText()}
   *                    returns the source code of the feature itself, and not an empty string.
   *                    So there seems to be no simple and good way to do this at the moment.
   *
   * @param keyword the keyword to look for
   * @param text the text in which to look for the keyword
   * @return true iff the first word in the text is the keyword
   */
  private boolean startsWithKeyword(String keyword, String text)
  {
    int i = 0;
    int len = text.length();

    while (i < len && Character.isWhitespace(text.charAt(i)))
      {
        i++;
      }

    return text.startsWith(keyword + " ", i) || text.startsWith(keyword + "\n", i);
  }

  /**
   * Get the source of a contract feature from the beginning of the line instead of its byte start position
   * and strip indentation (i.e. unindent block without changing relative indentation)
   *
   * @param cf the contract feature for which to return the source code
   * @return source of the contract feature with relative indentation intact
   */
  private String contractSrc(AbstractFeature cf)
  {
    var sr = cf.sourceRange();
    var sf = sr._sourceFile;
    return sf.sourceRange(sf.lineStartPos(sr.line()), sr.byteEndPos()).sourceText().stripIndent();
  }


  /**
   * Render the feature's documentation as HTML. If the feature has no local
   * comment, use available documentation from the features it redefines.
   *
   * @param af the feature being documented
   * @param relativeTo the feature whose page contains this comment
   * @param inherited whether to attribute this feature's local comment
   * @return the documentation as HTML, or an empty string if there is none to display
   */
  private String commentHtml(AbstractFeature af, AbstractFeature relativeTo, boolean inherited)
  {
    // Redefinition targets come from the frontend and may include internal
    // implementations, even though those were excluded from page collection.
    if (Util.isInternalFeature(af))
      {
        return "";
      }
    if (af.isUniverse())
      {
        return Html.processComment(FuzionConstants.UNIVERSE_NAME, universeComment());
      }
    // arguments that are defined on same line as feature have no comments.
    if ((af.isArgument() || af.isTypeParameter()) && af.pos().line() == af.outer().pos().line())
      {
        return "";
      }
    var commentLines = sourceCommentLines(af);

    if (commentLines.stream().allMatch(String::isBlank))
      {
        // NYI: UNDER DEVELOPMENT: need to find a way that does not spam the terminal with 2500 lines when just building the docs
        // if (af.redefines().isEmpty())
        //   {
        //     say_err("Warning: No comment found for " + af.qualifiedNameHuman());
        //   }

        return af.redefines().stream()
          .map(origin -> commentHtml(origin, relativeTo, true))
          .collect(Collectors.joining());
      }

    var result = Html.processComment(af.qualifiedNameHuman() + af.featureName().argCount() + "_", commentLines
      .stream()
      .map(l -> l.trim())
      .map(l -> l
        .replaceAll("^#", "")
        .replaceAll("^ ", ""))
      .collect(Collectors.joining(System.lineSeparator())));

    // Attribute only the feature that supplied the comment, when it can be linked.
    return inherited && !result.isBlank() && canReference(af)
      ? "<details class=\"cursor-pointer\" open><summary>Comment of <span class=fd-fname>"
        + relativeAnchor(af, relativeTo) + "</span></summary>" + result + "</details>"
      : result;
  }


  /**
   * Read the comment lines immediately preceding the declaration. For arguments
   * and type parameters, also include a comment immediately after the opening
   * parenthesis, without reading past it into the enclosing feature's comment.
   *
   * @param af the feature being documented
   * @return the raw comment lines with their {@code #} markers and indentation
   *         preserved, or an empty list if none were found
   */
  static ArrayList<String> sourceCommentLines(AbstractFeature af)
  {
    var result = new ArrayList<String>();
    var source = af.pos()._sourceFile;
    var line = af.pos().line() - 1;

    // NYI: OPTIMIZATION: use lexer to retrieve comments

    // Match lines whose first non-whitespace character is '#'.
    while (line > 0 && source.line(line).matches("(?s)^\\s*#.*"))
      {
        result.add(source.line(line));
        line--;
      }

    if (line > 0 && (af.isArgument() || af.isTypeParameter()))
      {
        // Match a comment after '(' in a feature signature, capturing from '#' onward:
        //
        //   some_feat(# first argument's comment
        //             arg i64) is
        var inline = Pattern.compile("(?s)^.*?\\(\\s*(#.*)$")
          .matcher(source.line(line));
        if (inline.matches())
          {
            result.add(inline.group(1));
          }
      }

    Collections.reverse(result);
    return result;
  }



  private static String universeComment()
  {
    var uri = FuzionHome._fuzionHome.normalize().toAbsolutePath().resolve("modules/base/src/universe.fz").toUri();
    try
      {
        return Files.readAllLines(Path.of(uri), StandardCharsets.UTF_8)
          .stream()
          .dropWhile(l -> !l.startsWith("# universe is the mother"))
          .map(l -> l.trim())
          .map(l -> l
            .replaceAll("^#", "")
            .replaceAll("^ ", ""))
          .collect(Collectors.joining(System.lineSeparator()))
          .trim();
      }
    catch (IOException e)
      {
        Errors.fatal("File universe.fz not found");
        return "";
      }
  }



  /**
   * the html encoded basename of the feature af
   * @param af
   * @return
   *
   */
  private String htmlEncodedBasename(AbstractFeature af)
  {
    return htmlEncodeNbsp(af.baseNameHuman());
  }


  /**
   * the html encoded qualified name of the feature af
   * @param af
   * @return
   *
   */
  private String htmlEncodedQualifiedName(AbstractFeature af)
  {
    return htmlEncodeNbsp(af.qualifiedNameHuman());
  }


  /**
   * the link [src] to the source file
   */
  private String source(AbstractFeature feature)
  {
    return "<a class='fd-src-link ml-5' href='" + featureURL(feature) + "'>[src]</a>";
  }


  /**
   * process the comment of a feature, in particular detects lines indented
   * five spaces relative to the # as code blocks and puts them into a runcode
   * box.
   *
   * @param name the name of the feature whose comment is being processed
   * @param s the comment that is being processed
   * @return the comment wrapped in HTML
   */
  static String processComment(String name, String s)
  {
    if (s.isBlank())
      {
        return "";
      }

    var codeNo = new Integer[]{0};
    var codeLines = new ArrayList<String>();
    var resultLines = new ArrayList<String>();


    String prevLine = "not empty";
    boolean inCodeblock = false;

    for (var l : s.lines().collect(Collectors.toList()))
      {
        if (l.startsWith("    ") && (prevLine.isBlank() || inCodeblock))
          {
            inCodeblock = true;

            /* code comment */
            codeLines.add(l);
          }
        else if (l.isBlank())
          {
            inCodeblock = false;

            /* avoid adding lots of line breaks after code comments */
            if (codeLines.isEmpty())
              {
                resultLines.add(l);
              }
          }
        else
          {
            inCodeblock = false;

            addCodeLines(name, codeNo, codeLines, resultLines);

            /* treat as normal line */
            var replacedLine = htmlEncode(l, false);

            resultLines.add(replacedLine);
          }
        prevLine = l;
      }

    addCodeLines(name, codeNo, codeLines, resultLines);

    return resultLines.stream().collect(Collectors.joining("<br />"));
  }


  /*
   * add codeLines to resultLines if there are any.
   */
  private static void addCodeLines(String name, Integer[] codeNo, ArrayList<String> codeLines,
    ArrayList<String> resultLines)
  {
    if (!codeLines.isEmpty())
      {
        /* dump codeLines into a fuzion-lang.dev runcode box */
        var id = ("fzdocs." + name + codeNo[0]).replace(" ", ""); // NYI: CLEANUP: better not to add spaces in the first place
        var code = codeLines
          .stream()
          .map(cl -> { return cl.replaceAll("^    ", ""); })
          .collect(Collectors.joining(System.lineSeparator()));
        resultLines.add(fillTemplate(RUNCODE_BOX_HTML, Map.of(
          "id", id,
          "rows", Integer.toString(Math.max(3, codeLines.size())),
          "code", escapePreformattedText(code))));
        codeLines.clear();
        codeNo[0]++;
      }
  }


  private static String escapePreformattedText(String text)
  {
    return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
  }


  private static String htmlEncode(String s, boolean spacesNoneBreaking)
  {

    Pattern p = Pattern.compile("(&|\"|'|<|>|\r|\n|\t|\\s)");
    Matcher m = p.matcher(s);
    var sb = new StringBuilder();
    while (m.find())
      {
        switch (s.charAt(m.toMatchResult().start()))
          {
          case '&' :
            m.appendReplacement(sb, "&amp;");
            break;
          case '"' :
            m.appendReplacement(sb, "&quot;");
            break;
          case '\'' :
            m.appendReplacement(sb, "&#39;");
            break;
          case '<' :
            m.appendReplacement(sb, "&lt;");
            break;
          case '>' :
            m.appendReplacement(sb, "&gt;");
            break;
          case '\r' :
            break;
          case '\n' :
            m.appendReplacement(sb, "<br />");
            break;
          case ' ' :
            if (spacesNoneBreaking)
              {
                m.appendReplacement(sb, "&nbsp;");
              }
            else
              {
                m.appendReplacement(sb, " ");
              }
            break;
          default:
            throw new Error("unexpected match");
          }
      }
    m.appendTail(sb);
    return sb.toString();
  }


  /*
   * html encode this string with non breaking spaces
   */
  private static String htmlEncodeNbsp(String s)
  {
    return htmlEncode(s, true);
  }


  /** Escape a double-quoted attribute without changing spaces or adding markup. */
  private static String htmlAttribute(String s)
  {
    return s.replace("&", "&amp;").replace("\"", "&quot;")
      .replace("<", "&lt;").replace(">", "&gt;")
      .replace("\r", "&#13;").replace("\n", "&#10;").replace("\t", "&#9;");
  }


  /**
   * get full html with doctype, head and body
   * @param qualifiedName the human-readable qualified name
   * @param bareHtml
   * @param directoryDepth the output directory depth below the documentation root
   * @return
   */
  private static String fullHtml(String qualifiedName, String bareHtml, int directoryDepth)
  {
    var root = upDirs(directoryDepth);
    return fillTemplate("""
      <!DOCTYPE html>
      <html lang="en">
      <head>
        <meta charset="utf-8" />
        <title>##name## | Fuzion Docs</title>
        <link rel="icon" sizes="32x32" href="##root##32.png">
        <link rel="stylesheet" type="text/css" href="##root##style.css" />
        <link rel="stylesheet" type="text/css" href="##root##standalone.css" />
        <script defer src="##root##ace.js"></script>
        <script defer src="##root##ace-mode-fuzion.js"></script>
        <script defer src="##root##standalone.js"></script>
      </head>
      <body class="standalone-docs">##body##</body>
      </html>
      """, Map.of(
        "name", String.join(" • ", java.util.List.of(qualifiedName.split("\\.")).reversed()),
        "root", root,
        "body", bareHtml));
  }


  /**
   * Build the feature's HTML anchor ID from its qualified name and argument
   * count, converting non-ASCII code points to {@code U+} notation before encoding.
   */
  private static String htmlID(AbstractFeature f)
  {
    return urlEncode(Docs.escapeNonAscii(f.qualifiedNameHuman() + "_" + f.arguments().size()));
  }


  /**
   * the URL of the feature af
   * @param f
   * @return
   */
  private String featureURL(AbstractFeature f)
  {
    return f.pos()._sourceFile._fileName
      .toString()
      .replaceFirst("\\{(.*?)\\.fum\\}", config.apiSrcDir() + "/$1")
      + "#l" + f.pos().line();
  }


  /**
   * URL-encode a prepared path segment or anchor string using UTF-8.
   */
  private static String urlEncode(String s)
  {
    return URLEncoder.encode(s, StandardCharsets.UTF_8);
  }

  /**
   * The URL of the feature
   * for full HTML URLs are relative, for bare HTML they are absolute
   * @param f the feature for which to create the relative URL
   * @param relativeTo the feature to which the URL should be relative to, ignored when bare HTML is generated
   * @return URL of feature f
   */
  private String featureRelativeURL(AbstractFeature f, AbstractFeature relativeTo)
  {
    return featureRelativeURL(f, null, relativeTo);
  }

  /**
   * The URL of the feature
   * for full HTML URLs are relative, for bare HTML they are absolute
   * @param f the feature for which to create the relative URL
   * @param module the module to which the link should point, e.g. for base module feature String there are different
   *               pages in base (docs/base/String+(no+arguments)/) and terminal (docs/terminal/String+(no+arguments)/)
   * @param relativeTo the feature to which the URL should be relative to, ignored when bare HTML is generated
   * @return URL of feature f
   */
  private String featureRelativeURL(AbstractFeature f, LibraryModule lm, AbstractFeature relativeTo)
  {
    String result;

    if (config.bare())
      {
        // use absolute URLs on the website to avoid links breaking
        // e.g. these two URLs show the exact same page, but a link starting with ../ behaves differently
        // https://fuzion-lang.dev/docs/base/Any+(no+arguments)
        // https://fuzion-lang.dev/docs/base/Any+(no+arguments)/index.html
        result = lm == null ? featureAbsoluteURL(f) : featureAbsoluteURL(f, lm);
      }
    else
      {
        if (relativeTo == null)
          {
            result = lm == null ? featureAbsoluteURL(f) : featureAbsoluteURL(f, lm);
          }
        else
          {
            String absURL = lm == null ? featureAbsoluteURL(f) : featureAbsoluteURL(f, lm);
            String absRef = lm == null ? featureAbsoluteURL(relativeTo) : featureAbsoluteURL(relativeTo, lm);

            result = relativePath(absURL, absRef);
          }
      }
    return result;
  }

  /**
   * Make a path relative based on another one
   * e.g. /foo/bar/file_1 based on /foo/other results in ../bar/file_1
   *
   * @param absolutePath the path that should be made relative
   * @param relativeTo the path to which it should be made relative to
   * @return a relative path
   */
  private String relativePath(String absoluteURL, String relativeTo)
  {
    // relative path should not be used when bare HTML with absolute paths is generated
    if (CHECKS) check
      (!config.bare());

    var u = new LinkedList<>(Arrays.asList(absoluteURL.split("/")));
    var r = new LinkedList<>(Arrays.asList(relativeTo.split("/")));
    while (!u.isEmpty() && !r.isEmpty() && u.get(0).equals(r.get(0)))
      {
        u.remove(0);
        r.remove(0);
      }

    String path = String.join("/", u);

    return upDirs(r.size()) + path + (path.isEmpty() ? "" : "/") + "index.html";
  }

  /**
   * Create a String to go up n directories
   */
  private static String upDirs(int n)
  {
    if (PRECONDITIONS) require
      (n >= 0);

    return n == 0 ? "./" : "../".repeat(n);
  }

  /**
   * the absolute URL of this feature
   */
  private String featureAbsoluteURL(AbstractFeature f)
  {
    return config.docsRoot() + "/" + libModule(f).name() + featureAbsoluteURL0(f) + "/";
  }

  /**
   * the absolute URL of this feature in the given module
   * @param module the module to which the link should point, e.g. for base module feature String there are different
   *               pages in base (docs/base/String+(no+arguments)/) and terminal (docs/terminal/String+(no+arguments)/)
   */
  private String featureAbsoluteURL(AbstractFeature f, LibraryModule module)
  {
    return config.docsRoot() + "/" + module.name() + featureAbsoluteURL0(f) + "/";
  }


  /** A search destination relative to the documentation root. */
  String searchURL(AbstractFeature f)
  {
    return lm.name() + featureAbsoluteURL0(f) + "/index.html";
  }


  /**
   * Derive depth from the canonical URL, which already maps cotypes to their
   * origin's directory. Include the module directory, but not a page filename.
   */
  private static String rootRelativeTo(AbstractFeature feature)
  {
    return upDirs(feature == null ? 0
      : 1 + (int) featureAbsoluteURL0(feature).chars().filter(c -> c == '/').count());
  }


  /** Shared search control for feature pages and the module overview. */
  private String searchControl(AbstractFeature relativeTo)
  {
    if (searchVersion == null) return "";
    var root = config.bare() ? config.docsRoot() + "/" : rootRelativeTo(relativeTo);
    var assets = (config.bare() ? config.docsRoot() + "-search/" : root + "search/") + searchVersion + "/";
    var index = assets + (config.bare() ? "search-index.json.gz" : "search-index.json");
    return fillTemplate("""
      <div class="fd-search" hidden data-docs-root="##root##" data-search-index="##index##">
        <input type="search" autocomplete="off" spellcheck="false"
               role="combobox" aria-autocomplete="list" aria-expanded="false"
               aria-label="Search for features"
               placeholder="Search for features">
        <div class="fd-search-popup" hidden>
          <p class="fd-search-status" role="status"></p>
          <ul class="fd-search-results" role="listbox"
              aria-label="Matching features"></ul>
        </div>
      </div>
      <script src="##assets##"></script>
      """, Map.of(
        "root", htmlAttribute(root),
        "index", htmlAttribute(index),
        "assets", htmlAttribute(assets + "search.js")));
  }

  /**
   * Build the URL path after the module name, encoding each feature segment.
   */
  private static String featureAbsoluteURL0(AbstractFeature f)
  {
    if (f.isUniverse())
      {
        return "";
      }
    if (f.isCotype())
      {
        return featureAbsoluteURL0(f.cotypeOrigin());
      }
    else
      {
        String prefix = f.outer().isCotype() ? "type.": "";
        return featureAbsoluteURL0(f.outer()) + "/" + prefix + urlEncode(Docs.featurePathSegment(f));
      }
  }

  private enum SignatureKind { FUNCTION, CONSTRUCTOR, FIELD, OTHER }

  // Keep link targets alongside text so HTML and search share naming decisions
  // without deriving plain text from markup or losing the page's type links.
  private record SignatureType(String name, boolean open, AbstractFeature link)
  {
    String text()
    {
      return name + (open ? "..." : "");
    }
  }
  private record SignatureParameter(boolean open, SignatureType constraint) {}
  private record SignatureArgument(String name, SignatureParameter parameter, SignatureType valueType) {}
  private record Signature(java.util.List<SignatureArgument> arguments, boolean ref, SignatureKind kind, SignatureType result) {}


  private SignatureType signatureType(AbstractType type)
  {
    return new SignatureType(type.toString(true), type.isOpenGeneric(),
      type.isParametricType() ? null : type.feature());
  }


  private SignatureParameter signatureParameter(AbstractFeature parameter)
  {
    return new SignatureParameter(parameter.isOpenTypeParameter(), signatureType(parameter.constraint()));
  }


  /**
   * Decide signature semantics once for both renderers.
   */
  private Signature signatureModel(AbstractFeature f)
  {
    // Inferred type parameters belong after their value argument, not in a
    // separate argument slot. Retain the page renderer's visibility policy.
    var freeTypes = f.typeArguments().filter(AbstractFeature::isFreeTypeParameter);
    var args = f.arguments().stream()
      .filter(a -> !freeTypes.contains(a))
      .filter(a -> a.isTypeParameter() || f.visibility().eraseTypeVisibility() == Visi.PUB)
      .map(a -> {
        var type = a.isTypeParameter() ? null : a.resultType();
        var parameter = a.isTypeParameter() ? a
          : type.isParametricType() && type.typeParameter().isFreeTypeParameter()
            ? type.typeParameter() : null;
        return new SignatureArgument(a.baseNameHuman(), parameter == null ? null : signatureParameter(parameter),
          type == null ? null : signatureType(type));
      }).toList();
    var kind = signatureWithArrow(f) ? SignatureKind.FUNCTION
      : f.isConstructor() ? SignatureKind.CONSTRUCTOR : f.isField() ? SignatureKind.FIELD : SignatureKind.OTHER;
    var result = kind == SignatureKind.FUNCTION || kind == SignatureKind.FIELD
      ? signatureType(f.resultType()) : null;
    return new Signature(args, f.isRef(), kind, result);
  }


  /** Arguments as HTML; filtering and type selection belong to the model. */
  private java.util.List<String> arguments(Signature signature, AbstractFeature relativeTo)
  {
    return signature.arguments().stream().map(a ->
      signatureMarkup("fd-feature", htmlEncodeNbsp(a.name()), null)
      + (a.valueType() == null ? "" : "&nbsp;" + anchorType(a.valueType(), relativeTo))
      + (a.parameter() == null ? "" : typeParameterConstraint(a.parameter(), relativeTo))).toList();
  }


  /** Plain-text signature ending for search results. */
  String searchSignatureTail(AbstractFeature f)
  {
    var signature = signatureModel(f);
    return (signature.ref() ? " ref" : "") + switch (signature.kind()) {
      case FUNCTION -> " => " + signature.result().text();
      case CONSTRUCTOR -> " is";
      case FIELD -> " " + signature.result().text();
      case OTHER -> "";
    };
  }


  /** Plain-text arguments for search results; these are display-only metadata. */
  String searchArguments(AbstractFeature f)
  {
    return signatureModel(f).arguments().stream()
      .map(a -> a.name()
        + (a.valueType() == null ? "" : " " + a.valueType().text())
        + (a.parameter() == null ? "" : (a.parameter().open() ? " ..." : "") + " : " + a.parameter().constraint().text()))
      .collect(Collectors.joining(", ", "(", ")"));
  }


  private String typeParameterConstraint(SignatureParameter parameter, AbstractFeature relativeTo)
  {
    return openTypeMarker(parameter.open())
      + "<span class='fd-keyword mx-5'>:</span>"
      + "<span class='fd-constraint'>" + anchorType(parameter.constraint(), relativeTo) + "</span>";
  }


  /**
   * render the navigation at the left side
   * @param start feature from which to start the list of features
   * @return html for the navigation, consisting of a list of modules and a list of features from the current module
   */
  private String navigation(AbstractFeature start, AbstractFeature relativeTo)
  {
    return config.bare() && navigationBareHTML != null
      ? navigationBareHTML  // cached navigation if absolute URLs are used
      : navigationModules(relativeTo) + "\n<ul class=\"fd-nav-tree white-space-no-wrap\">"
        + navigationFeatures(java.util.List.of(start), relativeTo) + "\n</ul>";
  }


  private static String sidebar(String navigation)
  {
    return fillTemplate("""
      <div class="sidenav">
        <button
          type="button"
          class="toggle-nav"
          aria-expanded="false"
          aria-controls="sidenav"
          aria-label="Toggle navigation"
          onclick="
            const nav = document.getElementById(this.getAttribute('aria-controls'));
            const hidden = nav.hidden;
            nav.hidden = !hidden;
            this.textContent = hidden ? '«' : '»';
            this.setAttribute('aria-expanded', hidden);
          "
        >
          »
        </button>
        <nav id="sidenav" hidden>##navigation##</nav>
      </div>""".indent(4), Map.of("navigation", navigation));
  }


  /**
   * render the tree style list of (constructor)features for the navigation on the left side
   * @param features    features that should be contained in the same block
   * @return rendered tree style block with sub blocks for inner features
   */
  private String navigationFeatures(java.util.List<AbstractFeature> features, AbstractFeature relativeTo)
  {
    if (features.isEmpty())
      {
        return ""; // nothing to do if list is empty, e.g. a feature has no inner features
      }

    var sb = new StringBuilder();
    var iter = features.iterator();
    do
      {
        var f = iter.next();

        var innerFeatures = lm.declaredFeaturesShallow(f).values().stream()
                              .filter(ft -> ft.definesType()
                                            && isVisible(ft))
                              .sorted(Comparator.comparing(ft -> ft.baseName(), String.CASE_INSENSITIVE_ORDER))
                              .collect(Collectors.toList());

        sb.append(fillTemplate("\n<li>##feature####children##</li>", Map.of(
          "feature", navFeatHtml(f, relativeTo),
          "children", innerFeatures.isEmpty()
            ? ""
            : "\n<ul>" + navigationFeatures(innerFeatures, relativeTo) + "\n</ul>")));
      }
    while (iter.hasNext());

    return sb.toString();
  }

  /**
   * generate html for a single feature in the tree style navigation on the left side
   * @param f feature for which to generate the html for
   * @return rendered html for the feature f
   */
  private String navFeatHtml(AbstractFeature f, AbstractFeature relativeTo)
  {
    var fName = htmlEncodedBasename(f) + (f.isUniverse() ? " (module " + lm.name() + ")" : "");
    return fillTemplate("<a href='##url##'>##name##</a>", Map.of(
      "url", featureRelativeURL(f, relativeTo),
      "name", fName));
  }


  /**
   * render list with modules for the navigation at the left side
   */
  private String navigationModules(AbstractFeature relativeTo)
  {
    String relativeToStr = relativeTo == null ? "" : featureAbsoluteURL(relativeTo);

    return fillTemplate("""
      <ul class="white-space-no-wrap">
        <li>
          <div><a href=##root##>Modules</a></div>
            <ul class="fd-module-list">
              ##modules##
            </ul>
        </li>
      </ul>
      """, Map.of(
      "modules", libModules.stream()
                               .map(m->m.name())
                               .map(s->fillTemplate("<li><a href=##url##>##name##</a></li>", Map.of(
                                 "url", config.bare() ? config.docsRoot() + "/" + s + "/" : relativePath("/" + s, relativeToStr),
                                 "name", s)))
                               .collect(Collectors.joining("\n")),
      "root", config.bare() ? config.docsRoot() + "/" : relativePath("", relativeToStr)));
  }


  /**
   * For LibraryFeatures return the features LibraryModule
   * otherwise the LibraryModule of this HTML object
   */
  private final LibraryModule libModule(AbstractFeature f)
  {
    return f instanceof LibraryFeature lf ? lf._libModule : lm;
  }


  /*-----------------------------  public methods  -----------------------------*/


  /**
   * the full content
   * @param directoryDepth the output directory depth below the documentation root
   * @return
   */
  String content(AbstractFeature af, int directoryDepth)
  {
    var main = mainSection(documentedFeatures.get(af), af);
    var toggleFeatureDetails = main.isEmpty() ? "" : """
      <button type="button" class="toggle-feature-details cursor-pointer" onclick="
        const entries = this.parentElement.querySelectorAll(':scope > details');
        const expand = this.textContent.trim() === 'Expand all';
        entries.forEach(entry => entry.open = expand);
        this.textContent = expand ? 'Collapse all' : 'Expand all';
      ">Expand all</button>
      """;

    var bareHtml =
      fillTemplate("""
          <!-- GENERATED BY FZDOCS -->
          <div class='fd'>
        ##sidebar##
            <div class="container">
              ##search##
              <section>##heading##</section>
              <section>
                ##main##
              </section>
              ##expand_btn##
            </div>
          </div>
          <div class=version-hash>##version##</div>
        """, Map.of(
          "heading",    headingSection(af),
          "main",       toggleFeatureDetails + main,
          "sidebar",    sidebar(navigation(lm.universe(), af)),
          "expand_btn", config.ignoreVisibility()
                          ? """
                            <button onclick="
                              for (let element of document.getElementsByClassName('fd-private')) {
                                element.hidden = !element.hidden;
                              }
                            ">Toggle hidden features</button>
                            """
                          : "",
          "version", Tool.fullVersion(),
          "search", searchControl(af)));

    return config.bare()
      ? bareHtml
      : fullHtml(lm.name() + "." + af.qualifiedNameHuman(), bareHtml, directoryDepth);
  }

  /**
   * The Module Page
   * @return
   */
  String modulePage()
  {
    // NYI: BUG: some things (e.g. html id or links) might break if there are spaces in a module name
    StringBuilder modPage = new StringBuilder();
    modPage.append(fillTemplate("""
      <!-- GENERATED BY FZDOCS -->
      <div class="fd">
      ##sidebar##
      <div class="container">
        ##search##
        <section><h1 hidden>Library Modules</h1><h1>Fuzion Library Modules</h1></section>
        <section>
      """, Map.of("sidebar", sidebar(navigationModules(null)), "search", searchControl(null))));

    for (LibraryModule mod : libModules)
      {
        modPage.append(fillTemplate("""
          <details id="##name##" class="cursor-pointer">
            <summary>
              <span class="overflow-wrap-break-word fz-code fd-signature">
                <a class="fd-feature font-weight-600 ml-2" href="##url##">##name##</a>
                <a class="fd-anchor-sign mr-2" href="###name##">#</a>
              </span>
            </summary>
          </details>
          """, Map.of("url",  mod.name() + "/index.html",
                      "name", mod.name())));
      }

    modPage.append("""
        </section>
      </div>
      </div>
      """);

    return config.bare() ? modPage.toString(): fullHtml("Modules", modPage.toString(), 0);
  }


}
