package demo;

import dagger.internal.DaggerGenerated;
import dagger.internal.Factory;
import dagger.internal.Preconditions;
import dagger.internal.QualifierMetadata;
import dagger.internal.ScopeMetadata;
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
public final class GraphModule_ProvideTagFactory implements Factory<Tag> {
  private final GraphModule module;

  public GraphModule_ProvideTagFactory(GraphModule module) {
    this.module = module;
  }

  @Override
  public Tag get() {
    return provideTag(module);
  }

  public static GraphModule_ProvideTagFactory create(GraphModule module) {
    return new GraphModule_ProvideTagFactory(module);
  }

  public static Tag provideTag(GraphModule instance) {
    return Preconditions.checkNotNullFromProvides(instance.provideTag());
  }
}
