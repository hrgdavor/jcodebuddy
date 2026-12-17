package demo;

import dagger.Binds;
import dagger.Module;

import javax.inject.Singleton;

@Module
public abstract class ExtraModule {

	@Binds @Singleton
	abstract Other bindOther(OtherImpl impl);
}