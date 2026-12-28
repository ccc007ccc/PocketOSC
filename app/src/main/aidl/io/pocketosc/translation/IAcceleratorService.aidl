package io.pocketosc.translation;
import io.pocketosc.translation.IAcceleratorSession;

/** Private process boundary. The application owns the verified model lease. */
interface IAcceleratorService {
    IAcceleratorSession open(String model, @nullable String projector, int threads, int maxSteps);
}
