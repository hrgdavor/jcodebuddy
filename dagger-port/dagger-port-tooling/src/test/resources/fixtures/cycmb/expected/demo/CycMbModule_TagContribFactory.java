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
public final class CycMbModule_TagContribFactory implements Factory<Set<String>> {
  private final Provider<HandlerA> handlerAProvider;

  private final Provider<HandlerB> handlerBProvider;

  public CycMbModule_TagContribFactory(Provider<HandlerA> handlerAProvider, Provider<HandlerB> handlerBProvider) {
    this.handlerAProvider = handlerAProvider;
    this.handlerBProvider = handlerBProvider;
  }

  @Override
  public Set<String> get() {
    return tagContrib(handlerAProvider.get(), handlerBProvider.get());
  }

  public static CycMbModule_TagContribFactory create(javax.inject.Provider<HandlerA> handlerAProvider, javax.inject.Provider<HandlerB> handlerBProvider) {
    return new CycMbModule_TagContribFactory(Providers.asDaggerProvider(handlerAProvider), Providers.asDaggerProvider(handlerBProvider));
  }

  public static CycMbModule_TagContribFactory create(Provider<HandlerA> handlerAProvider, Provider<HandlerB> handlerBProvider) {
    return new CycMbModule_TagContribFactory(handlerAProvider, handlerBProvider);
  }

  public static Set<String> tagContrib(HandlerA handlerA, HandlerB handlerB) {
    return Preconditions.checkNotNullFromProvides(CycMbModule.tagContrib(handlerA, handlerB));
  }
}
