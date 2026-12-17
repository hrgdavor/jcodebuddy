package demo;

import dagger.internal.DaggerGenerated;
import dagger.internal.Factory;
import dagger.internal.Preconditions;
import dagger.internal.Provider;
import dagger.internal.Providers;
import dagger.internal.QualifierMetadata;
import dagger.internal.ScopeMetadata;
import java.util.Set;
import javax.annotation.processing.Generated;

@ScopeMetadata("javax.inject.Singleton")
@QualifierMetadata
@DaggerGenerated
@Generated(
  value = "dagger.internal.codegen.ComponentProcessor",
  comments = "https://dagger.dev"
)
@SuppressWarnings({
  "unchecked",
  "rawtypes",
  "KotlinInternal",
  "KotlinInternalInJava",
  "cast",
  "deprecation",
  "nullness:initialization.field.uninitialized"
})
public final class GraphModule_JoinFactory implements Factory<String> {
  private final GraphModule module;

  private final Provider<Set<String>> labelsProvider;

  public GraphModule_JoinFactory(GraphModule module, Provider<Set<String>> labelsProvider) {
    this.module = module;
    this.labelsProvider = labelsProvider;
  }

  @Override
  public String get() {
    return join(module, labelsProvider.get());
  }

  public static GraphModule_JoinFactory create(GraphModule module, javax.inject.Provider<Set<String>> labelsProvider) {
    return new GraphModule_JoinFactory(module, Providers.asDaggerProvider(labelsProvider));
  }

  public static GraphModule_JoinFactory create(GraphModule module, Provider<Set<String>> labelsProvider) {
    return new GraphModule_JoinFactory(module, labelsProvider);
  }

  public static String join(GraphModule instance, Set<String> labels) {
    return Preconditions.checkNotNullFromProvides(instance.join(labels));
  }
}
