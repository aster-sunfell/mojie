package com.mojie.architecture;

import static com.tngtech.archunit.core.domain.JavaClass.Predicates.*;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.*;
import static org.junit.jupiter.api.Assertions.*;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.*;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ModuleRulesTest {
  private static final DescribedPredicate<JavaClass> BUSINESS_CLASSES =
      resideInAPackage("com.mojie.*..").and(resideOutsideOfPackages(
          "com.mojie.common..", "com.mojie.config..", "com.mojie.infrastructure.."));

  @Test
  void contentAndCommonHaveNoBusinessBackEdges() {
    noClasses()
        .that()
        .resideInAnyPackage("..content.service..", "..content.repository..", "..content.model..")
        .should()
        .dependOnClassesThat(BUSINESS_CLASSES.and(resideOutsideOfPackage("com.mojie.content..")))
        .check(LayerRulesTest.CLASSES);
    classes()
        .that().resideInAPackage("com.mojie.common..")
        .should().onlyDependOnClassesThat(
            resideOutsideOfPackage("com.mojie..").or(resideInAPackage("com.mojie.common..")))
        .check(LayerRulesTest.CLASSES);
  }

  @Test
  void businessModuleDependenciesAreAcyclic() {
    // HTTP entry points can coordinate several modules, e.g. a chapter save with proposal reviews.
    slices().matching("com.mojie.(*)..")
        .should().beFreeOfCycles()
        .check(LayerRulesTest.CLASSES.that(
            BUSINESS_CLASSES.and(resideOutsideOfPackage("com.mojie.*.api.."))));
  }

  @Test
  void onlyChapterServiceWritesOfficialContentAndHistory() {
    for (JavaClass type : LayerRulesTest.CLASSES) {
      for (JavaMethodCall call : type.getMethodCallsFromSelf()) {
        String owner = call.getTargetOwner().getName(), method = call.getTarget().getName();
        if ((owner.equals("com.mojie.content.repository.ChapterRepository")
                && method.equals("updateContentIfVersionMatches"))
            || (owner.equals("com.mojie.content.repository.RevisionRepository")
                && Set.of("insert", "insertCreate").contains(method)))
          assertEquals(
              "com.mojie.content.service.ChapterService", type.getName(), call.getDescription());
      }
    }
  }
}
