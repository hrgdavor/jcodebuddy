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
public final class CycMbModule_ProvideTagFactory implements Factory<Tag> {
  private final CycMbModule module;

  private final Provider<HandlerA> handlerAProvider;

  private final Provider<HandlerB> handlerBProvider;

  private final Provider<Set<String>> tagsProvider;

  public CycMbModule_ProvideTagFactory(CycMbModule module, Provider<HandlerA> handlerAProvider, Provider<HandlerB> handlerBProvider, Provider<Set<String>> tagsProvider) {
    this.module = module;
    this.handlerAProvider = handlerAProvider;
    this.handlerBProvider = handlerBProvider;
    this.tagsProvider = tagsProvider;
  }

  @Override
  public Tag get() {
    return provideTag(module, handlerAProvider.get(), handlerBProvider.get(), tagsProvider.get());
  }

  public static CycMbModule_ProvideTagFactory create(CycMbModule module, javax.inject.Provider<HandlerA> handlerAProvider, javax.inject.Provider<HandlerB> handlerBProvider, javax.inject.Provider<Set<String>> tagsProvider) {
    return new CycMbModule_ProvideTagFactory(module, Providers.asDaggerProvider(handlerAProvider), Providers.asDaggerProvider(handlerBProvider), Providers.asDaggerProvider(tagsProvider));
  }

  public static CycMbModule_ProvideTagFactory create(CycMbModule module, Provider<HandlerA> handlerAProvider, Provider<HandlerB> handlerBProvider, Provider<Set<String>> tagsProvider) {
    return new CycMbModule_ProvideTagFactory(module, handlerAProvider, handlerBProvider, tagsProvider);
  }

  public static Tag provideTag(CycMbModule instance, HandlerA handlerA, HandlerB handlerB, Set<String> tags) {
    return Preconditions.checkNotNullFromProvides(instance.provideTag(handlerA, handlerB, tags));
  }
}
