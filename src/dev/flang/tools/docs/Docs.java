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
 * Source of class Docs
 *
 *---------------------------------------------------------------------*/

package dev.flang.tools.docs;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.GZIPOutputStream;

import dev.flang.ast.AbstractFeature;
import dev.flang.fe.FrontEnd;
import dev.flang.fe.LibraryFeature;
import dev.flang.fe.LibraryModule;
import dev.flang.fe.Module;

import dev.flang.tools.FuzionHome;
import dev.flang.util.ANY;
import dev.flang.util.Errors;
import dev.flang.util.FuzionConstants;
import dev.flang.util.List;

public class Docs extends ANY
{

  /**
   * Version scripts and catalogue together: module-relative imports then stay
   * within one immutable bundle, including across dynamic website navigation.
   * A separate, unversioned marker lets old tabs recognize a retired bundle.
   */
  private static String searchBundle(Path destination, String catalogue) throws IOException
  {
    var files = new LinkedHashMap<String, byte[]>();
    for (var name : java.util.List.of("search.js", "search-core.js", "fuzzysort.js", "fuzzysort.LICENSE"))
      {
        files.put(name, Files.readAllBytes(destination.resolve("search").resolve(name)));
      }
    files.put("search-index.json", catalogue.getBytes(StandardCharsets.UTF_8));
    try
      {
        var digest = MessageDigest.getInstance("SHA-256");
        files.forEach((name, bytes) -> {
          digest.update(name.getBytes(StandardCharsets.UTF_8));
          digest.update(java.nio.ByteBuffer.allocate(Long.BYTES).putLong(bytes.length).array());
          digest.update(bytes);
        });
        var version = HexFormat.of().formatHex(digest.digest());
        var bundle = destination.resolve("search").resolve(version);
        Files.createDirectories(bundle);
        for (var entry : files.entrySet())
          {
            Files.write(bundle.resolve(entry.getKey()), entry.getValue());
            // The website requests this representation explicitly; standalone
            // docs use plain JSON without needing server compression support.
            if (entry.getKey().equals("search-index.json"))
              {
                try (var gzip = new GZIPOutputStream(Files.newOutputStream(bundle.resolve(entry.getKey() + ".gz"))))
                  {
                    gzip.write(entry.getValue());
                  }
              }
          }
        Files.writeString(destination.resolve("search/current.txt"), version + "\n");
        return version;
      }
    catch (NoSuchAlgorithmException e)
      {
        throw new AssertionError(e);
      }
  }

  /** Escape a string for the generated UTF-8 search catalogue. */
  private static String jsonString(String text)
  {
    var result = new StringBuilder("\"");
    for (int i = 0; i < text.length(); i++)
      {
        var c = text.charAt(i);
        if (c == '"' || c == '\\')
          {
            result.append('\\').append(c);
          }
        else if (c < 0x20)
          {
            result.append(String.format("\\u%04x", (int) c));
          }
        else
          {
            result.append(c);
          }
      }
    return result.append('"').toString();
  }

  private record SearchEntry(String name, String qualifiedName, String module, String signatureArguments, String signatureTail, String url, String inheritedFrom)
  {
    String json()
    {
      return "{\"name\":" + jsonString(name)
        + ",\"qualifiedName\":" + jsonString(qualifiedName)
        + ",\"module\":" + jsonString(module)
        + ",\"signatureArguments\":" + jsonString(signatureArguments)
        + ",\"signatureTail\":" + jsonString(signatureTail)
        + ",\"url\":" + jsonString(url)
        + (inheritedFrom.isEmpty() ? "" : ",\"inheritedFrom\":" + jsonString(inheritedFrom)) + "}";
    }
  }


  /** Matches non-ASCII code points in module names and anchor IDs. */
  private static final Pattern nonAsciiPattern = Pattern
    .compile("[^\\x00-\\x7F]");

  /** Matches non-ASCII code points and slashes within a feature name. */
  private static final Pattern featurePathEscapePattern = Pattern
    .compile("[^\\x00-\\x7F]|/");


  /*--------------------------  constructors  ---------------------------*/


  /*--------------------------  methods  ---------------------------*/


  /**
   * Get the declared features of f as collection
   * @param f the feature for which the declared features are to be returned
   * @return a collection of the declared features of f
   */
  private static Collection<AbstractFeature> declaredFeatures(Module feModule, AbstractFeature f)
  {
    return feModule
      .declaredFeatures(f)
      .values();
  }


  /**
   * Get declared and inherited features from the frontend.
   * @param f the feature whose declared and inherited members are requested
   * @return the members before documentation visibility filtering
   */
  private static Stream<AbstractFeature> allInnerAndInheritedFeatures(Module feModule, AbstractFeature f)
  {
    var result = new List<AbstractFeature>();
    feModule.forEachDeclaredOrInheritedFeature(f, af -> result.add(af));
    return result
      .stream();
  }


  /**
   * Do a breadth first traversal of declared features, passing found features
   * to consumer c. Exclude internal and anonymous implementation subtrees, but
   * continue through ordinary private scopes to discover their public members.
   * @param c
   * @param start
   */
  private static void breadthFirstTraverse(Module feModule, Consumer<AbstractFeature> c, AbstractFeature start)
  {
    // NYI: UNDER DEVELOPMENT: currently pages for private features inside public ones are included, see #8425

    Queue<AbstractFeature> queue = new LinkedList<>();
    queue.add(start);
    while (!queue.isEmpty())
      {
        var head = queue.remove();
        if (!Util.isInternalFeature(head))
          {
            c.accept(head);
            queue.addAll(declaredFeatures(feModule, head));
          }
      }
  }


  /**
   * parse arguments passed to fzdocs
   * @param args
   * @return
   * @throws FileNotFoundException
   * @throws IOException
   */
  private static DocsOptions parseArgs(String[] args) throws FileNotFoundException, IOException
  {
    if (args.length < 1)
      {
        Errors.fatal(usage());
      }

    if (Stream.of(args).anyMatch(arg -> arg.equals("-styles")))
      {
        return new DocsOptions(null, null, null, false, true, false, true);
      }

    String apiSrcDir = null;
    var apiSrcDirArg = Stream.of(args).filter(s->s.startsWith("-api-src=")).collect(Collectors.toList());
    if (apiSrcDirArg.size() >= 1)
      {
        if (apiSrcDirArg.size() == 1)
          {
            apiSrcDir = apiSrcDirArg.getFirst().replace("-api-src=", "");
          }
        else
          {
            Errors.fatal("option '-api-src' specified multiple times");
          }
      }

    String docsRoot = null;
    var docsRootArg = Stream.of(args).filter(s->s.startsWith("-docs-root=")).collect(Collectors.toList());
    if (docsRootArg.size() >= 1)
      {
        if (docsRootArg.size() == 1)
          {
            docsRoot = docsRootArg.getFirst().replace("-docs-root=", "");
          }
        else
          {
            Errors.fatal("option '-docs-root' specified multiple times");
          }
      }

    var destination = parseDestination(args);

    var bare = Stream.of(args).anyMatch(arg -> arg.equals("-bare"));
    var ignoreVisibility = Stream.of(args).anyMatch(arg -> arg.equals("-ignoreVisibility"));
    var noSearch = Stream.of(args).anyMatch(arg -> arg.equals("-no-search"));
    return new DocsOptions(destination, docsRoot, apiSrcDir, bare, false, ignoreVisibility, noSearch);
  }


  /**
   * parse destination for fzdocs
   * @param args
   * @return
   */
  private static Path parseDestination(String[] args)
  {
    var outputPath = Stream.of(args).reduce((first, second) -> second).get();
    return Path.of(".").resolve(outputPath);
  }


  /**
   * print file to stdout
   * @param file
   * @throws FileNotFoundException
   * @throws IOException
   */
  private static void echoFile(String file) throws FileNotFoundException, IOException
  {
    try (BufferedReader br = new BufferedReader(new FileReader(file)))
      {
        String line;
        while ((line = br.readLine()) != null)
          {
            say(line);
          }
      }
  }


  /**
   * get usage info
   * @return
   */
  @Deprecated
  private static String usage()
  {
    return """
      Usage: fzdoc [-bare] [-no-search] [-api-src=<path>] <destination>
      or     fzdoc -styles
      """;
  }


  /**
   * should this feature be ignored in docs?
   * @param af
   * @return
   */
  // NYI: UNDER DEVELOPMENT: we want to ignore most but not all fields
  // but how to distinguish?
  private static boolean ignoreFeature(AbstractFeature af, boolean ignoreVisibility)
  {
    if (af.isUniverse())
      {
        return false;
      }

    return Util.isInternalFeature(af)
      || !(ignoreVisibility || Util.isVisible(af))
      || af.isCotype()
      || (Util.isArgument(af) && !Util.isConstructorArgument(af))
      || af.baseName().equals(FuzionConstants.RESULT_NAME);
  }


  /** Do not expose implementation helpers nested in hidden features in search. */
  private static boolean searchableFeature(AbstractFeature af, boolean ignoreVisibility)
  {
    for (var f = af; !f.isUniverse(); f = f.outer())
      {
        var visible = f.isCotype() ? f.cotypeOrigin() : f;
        if (ignoreFeature(visible, ignoreVisibility))
          {
            return false;
          }
      }
    return !af.isUniverse();
  }


  /**
   * Replace non-ASCII code points with their {@code U+} hexadecimal notation.
   */
  static String escapeNonAscii(String text)
  {
    return escapeCodePoints(text, nonAsciiPattern);
  }


  /**
   * Convert non-ASCII code points and slashes in a feature name to {@code U+}
   * notation for use in both filesystem paths and links.
   */
  static String featurePathSegment(AbstractFeature f)
  {
    return escapeCodePoints(f.featureName().toString(), featurePathEscapePattern);
  }


  /**
   * Replace each code point matched by the pattern with its {@code U+} notation.
   */
  private static String escapeCodePoints(String text, Pattern pattern)
  {
    return pattern.matcher(text)
      .replaceAll(match -> String.format("U+%04X", match.group().codePointAt(0)));
  }


  /**
   * Build the feature's output directory path relative to the docs root.
   * @param f the feature for which to get the path for
   * @param module the module for which the docs are created
   * @param modulePrefix whether the module prefix should be included in the path
   */
  private static String featurePath(AbstractFeature f, LibraryModule module, boolean modulePrefix)
  {
    if (f.isUniverse())
      {
        return "";
      }

      // docs are generated per module, for features in universe add the module's folder
      String path = (modulePrefix && f.outer().isUniverse()) ? escapeNonAscii(module.name()) + "/" : "";

      path += f.isCotype() ? (featurePath(f.cotypeOrigin(), module, false) + "/" + "type.")
                           : (featurePath(f.outer(), module, true) + featurePathSegment(f)) + "/";

    return path
      .replace(" ", "+");
  }


  /**
   * Documentation is built from library features; report a broken frontend
   * assumption with the feature's identity rather than an unexplained cast.
   */
  private static final LibraryFeature lf(AbstractFeature af)
  {
    if (af instanceof LibraryFeature feature)
      {
        return feature;
      }
    throw new IllegalStateException("Expected a library feature for documentation: "
      + af.qualifiedNameHuman() + " (" + af.getClass().getName() + ")");
  }


  /**
   * Prefer the owner if it has a generated page; otherwise choose a stable
   * destination, including when the owner is excluded from documentation.
   * Features exposed by no generated module have no search entry.
   */
  private static Optional<LibraryModule> searchModule(LibraryFeature feature, Collection<LibraryModule> modules)
  {
    return modules.stream()
      .filter(feature::showInMod)
      .min(Comparator.comparing((LibraryModule module) -> module != feature._libModule)
        .thenComparing(LibraryModule::name));
  }


  /**
   * Generate a list of all fuzion modules available in build/modules
   */
  private static List<String> allModules()
  {
    List<String> modules = null;
    try
      {
        modules = Files
          .list(FuzionHome._fuzionHome.resolve("modules"))
          .filter(Files::isRegularFile)
          .map(Path::getFileName)
          .map(Path::toString)
          .filter(name -> name.endsWith(FuzionConstants.MODULE_FILE_SUFFIX))
          // exclude Java Modules from API docs
          // NYI: BUG: java.base contains features whose docs filename would be
          // too long, leading to exceptions.
          .filter(name -> !name.startsWith("java."))
          .map(name -> name.substring(0, name.lastIndexOf('.')))
          // NYI: BUG: this pulls in java.base
          .filter(name -> !name.equals("fz_cmd"))
          .collect(List.collector());
      }
    catch (Exception e)
      {
        e.printStackTrace();
      }

    if (POSTCONDITIONS) ensure
      (!modules.isEmpty());

    return modules;
  }


  /**
   * main of fzdocs
   */
  public static void main(String[] args) throws Exception
  {
    var config = parseArgs(args);
    if (config.printCSSStyles())
      {
        echoFile("./assets/docs/style.css");
        System.exit(0);
        return;
      }

    var p = FrontEnd.feModule(
        FuzionHome._fuzionHome,
        allModules() // generate API docs for all modules (except Java ones)
      );
    var universe = p.v0();
    var feModule = p.v1();

    // get all modules
    var all_modules = allInnerAndInheritedFeatures(feModule, universe)
              .map(af->lf(af)._libModule)
              .distinct()
              .filter(m->!m.name().equals(FuzionConstants.MAIN_MODULE_NAME)) // NYI: CLEANUP: Don't generate page for main module. Is there a better way to do this?
              .collect(Collectors.toCollection(List::new));

    // Collect features selected for documentation pages across all modules,
    // with their declared and inherited members grouped by kind.
    var documentedFeatures = new HashMap<AbstractFeature, Map<AbstractFeature.Kind, TreeSet<AbstractFeature>>>();

    breadthFirstTraverse(feModule, feature -> {
      if (ignoreFeature(feature, config.ignoreVisibility()))
        {
          return;
        }
      var s = allInnerAndInheritedFeatures(feModule, feature)
        .filter(af -> !ignoreFeature(af, config.ignoreVisibility()));

      Stream<AbstractFeature> st = Stream.empty();
      if (feature.hasCotype())
        {
          var tf = feature.cotype();
          st = allInnerAndInheritedFeatures(feModule, tf)
            .filter(af -> !ignoreFeature(af, config.ignoreVisibility()));
        }

      var members = Stream
        .concat(s, st)
        .collect(Collectors.groupingBy(x -> x.kind(), Collectors.toCollection(TreeSet::new)));
      documentedFeatures.put(feature, members);
    }, universe);


    String searchVersion = null;
    if (!config.noSearch())
      {
        var searchEntries = new HashSet<SearchEntry>();
        var searchRenderers = new HashMap<LibraryModule, Html>();
        var receivers = new HashMap<AbstractFeature, LibraryModule>();

        // Collect before rendering so every page references the final bundle hash.
        for (var af : documentedFeatures.keySet())
          {
            if (searchableFeature(af, config.ignoreVisibility()))
              {
                searchModule(lf(af), all_modules).ifPresent(module -> {
                  var htmlTool = searchRenderers.computeIfAbsent(module,
                    m -> new Html(config, documentedFeatures, universe, m, all_modules, ""));
                  searchEntries.add(new SearchEntry(af.baseNameHuman(), af.qualifiedNameHuman(),
                    module.name(), htmlTool.searchArguments(af),
                    htmlTool.searchSignatureTail(af), htmlTool.searchURL(af), ""));
                  receivers.put(af, module);
                });
              }
          }
        // Finish declaration metadata first, then add receiver-specific names.
        receivers.forEach((receiver, module) -> {
          var htmlTool = searchRenderers.get(module);
          for (var member : htmlTool.inheritedSearchFeatures(receiver))
            {
              // Only include members with a generated declaration page.
              // The receiver supplies the searchable name; the link opens
              // the canonical declaration.
              if (!documentedFeatures.containsKey(member)) continue;
              searchModule(lf(member), all_modules).ifPresent(declarationModule -> {
                var declaration = searchRenderers.computeIfAbsent(declarationModule,
                  m -> new Html(config, documentedFeatures, universe, m, all_modules, ""));
                searchEntries.add(new SearchEntry(member.baseNameHuman(), htmlTool.searchQualifiedName(member, receiver),
                  module.name(), htmlTool.searchArguments(member), htmlTool.searchSignatureTail(member),
                  declaration.searchURL(member), member.outer().qualifiedNameHuman()));
              });
            }
        });
        if (searchEntries.isEmpty())
          {
            throw new IllegalStateException("No searchable features found; refusing to publish an empty catalogue.");
          }
        var catalogue = searchEntries.stream()
          .sorted(Comparator.comparing(SearchEntry::url).thenComparing(SearchEntry::qualifiedName).thenComparing(SearchEntry::json))
          .map(SearchEntry::json)
          .collect(Collectors.joining(",\n", "[\n", "\n]\n"));
        searchVersion = searchBundle(config.destination(), catalogue);
        Files.writeString(config.destination().resolve("search-index.json"), catalogue);
      }

    // generate documentation per module
    for (var module : all_modules)
      {
        var htmlTool = new Html(config, documentedFeatures, universe, module, all_modules, searchVersion);

        documentedFeatures
          .keySet()
          .stream()
          .filter(af -> af.isUniverse() || lf(af).showInMod(module))
          .forEach(af -> {
            var path = af.isUniverse()
                                        ? config.destination().resolve(module.name())
                                        : config.destination().resolve(featurePath(af, module, true));
            path.toFile().mkdirs();

            var file = new File(path.toFile(), "index.html");
            try (FileWriter writer = new FileWriter(file))
              {
                var directoryDepth = config.destination().relativize(path).getNameCount();
                var output = htmlTool.content(af, directoryDepth);
                writer.write(output);
              }
            catch (IOException e)
              {
                throw new Error("file not writable: " + file.getPath());
              }
          });
      }

    // generate overview page of modules
    var path = config.destination();
    path.toFile().mkdirs();
    var htmlTool = new Html(config, documentedFeatures, universe, all_modules.getFirst(), all_modules, searchVersion);

    var file = new File(path.toFile(), "index.html");
    try (FileWriter writer = new FileWriter(file))
      {
        writer.write(htmlTool.modulePage());
      }
    catch (IOException e)
      {
        throw new Error("file not writable: " + file.getPath());
      }

  }


}
