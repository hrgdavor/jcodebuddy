package demo;

import dagger.internal.DaggerGenerated;
import dagger.internal.Factory;
import dagger.internal.Preconditions;
import dagger.internal.QualifierMetadata;
import dagger.internal.ScopeMetadata;
import javax.annotation.processing.Generated;

@ScopeMetadata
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
public final class GraphModule_LabelFactory implements Factory<String> {
  public GraphModule_LabelFactory() {
  }

  @Override
  public String get() {
    return label();
  }

  public static GraphModule_LabelFactory create() {
    return new GraphModule_LabelFactory();
  }

  public static String label() {
    return Preconditions.checkNotNullFromProvides(GraphModule.label());
  }
}
