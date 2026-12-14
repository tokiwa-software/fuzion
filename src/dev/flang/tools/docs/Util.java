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
 * Source of class Util
 *
 *---------------------------------------------------------------------*/

package dev.flang.tools.docs;

import java.util.function.UnaryOperator;
import java.util.regex.Pattern;

import dev.flang.ast.AbstractFeature;
import dev.flang.ast.Visi;
import dev.flang.fe.LibraryModule;
import dev.flang.util.ANY;

public class Util extends ANY
{
  private static final Pattern NON_ASCII = Pattern.compile("[^\\x00-\\x7F]");
  private static final Pattern FEATURE_PATH_ESCAPE = Pattern.compile("[^\\x00-\\x7F]|/");


  static String asciiName(String name)
  {
    return escapeCodePoints(name, NON_ASCII);
  }


  private static String escapeCodePoints(String name, Pattern pattern)
  {
    return pattern.matcher(name)
      .replaceAll(match -> String.format("U+%04X", match.group().codePointAt(0)));
  }


  /**
   * Directory below the documentation root, with feature names formatted for
   * either the filesystem or a URL. Cotypes share their origin's page.
   */
  static String pageDirectory(AbstractFeature feature, LibraryModule module, UnaryOperator<String> formatName)
  {
    if (feature.isUniverse())
      {
        return module.name();
      }
    if (feature.isCotype())
      {
        return pageDirectory(feature.cotypeOrigin(), module, formatName);
      }
    var outer = feature.outer();
    var prefix = outer.isCotype() ? "type." : "";
    return pageDirectory(outer, module, formatName) + "/" + prefix
      + formatName.apply(escapeCodePoints(feature.featureName().toString(), FEATURE_PATH_ESCAPE));
  }



  /**
   * Is the feature an argument?
   *
   * @param feature
   * @return
   */
  static boolean isArgument(AbstractFeature feature)
  {
    return feature.outer() != null &&
     feature.outer()
      .arguments()
      .stream()
       .anyMatch(f -> f.equals(feature));
  }

  /**
   * Is this a value argument of a constructor, accessible like a field?
   */
  static boolean isConstructorArgument(AbstractFeature feature)
  {
    return isArgument(feature) && feature.isField() && feature.outer().isConstructor();
  }



  /**
   * Is the feature or the type it is defining visible outside of its module?
   * @param af
   */
  public static boolean isVisible(AbstractFeature af)
  {
    return af.visibility() == Visi.PRIVPUB
        || af.visibility() == Visi.MODPUB
        || af.visibility() == Visi.PUB;
  }


  /**
   * Is this declaration part of an internal or anonymous implementation?
   * Public members inside such scopes are internal too. Ordinary private
   * scopes do not affect this check. Cotypes represent their original feature's
   * type namespace and are checked through that origin.
   */
  static boolean isInternalFeature(AbstractFeature af)
  {
    boolean result = false;
    for (var f = af; !result && f != null && !f.isUniverse(); f = f.outer())
      {
        if (f.isCotype())
          {
            f = f.cotypeOrigin();
          }
        result = f.featureName().isInternal() || f.featureName().isNameless();
      }
    return result;
  }

}
