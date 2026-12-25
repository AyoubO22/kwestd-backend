package be.ayoubo.kwestd.jobs;

import java.nio.file.Path;
import java.util.List;

import be.ayoubo.kwestd.catalog.CatalogImporter;
import be.ayoubo.kwestd.reco.InteractionImporter;
import be.ayoubo.kwestd.reco.ModelService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/** java -jar kwestd.jar --spring.profiles.active=job JOB [FILE] */
@Component
@Profile("job")
class JobRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(JobRunner.class);

    private final CatalogImporter catalog;
    private final InteractionImporter interactions;
    private final ModelService models;

    JobRunner(CatalogImporter catalog, InteractionImporter interactions, ModelService models) {
        this.catalog = catalog;
        this.interactions = interactions;
        this.models = models;
    }

    @Override
    public void run(ApplicationArguments arguments) throws Exception {
        List<String> args = arguments.getNonOptionArgs();
        switch (args.isEmpty() ? "" : args.getFirst()) {
            case "import-catalog" -> {
                CatalogImporter.Run run = catalog.run(file(args));
                log.info("{}", run);
                if (!run.status().equals("SUCCEEDED")) {
                    throw new IllegalStateException("Import refused: " + run.failure());
                }
            }
            case "import-interactions" -> log.info("{}", interactions.run(file(args)));
            case "evaluate" -> System.out.println(models.evaluate());
            case "train" -> models.train();
            default -> throw new IllegalArgumentException("Jobs: import-catalog FILE, import-interactions FILE, evaluate, train");
        }
    }

    private static Path file(List<String> args) {
        if (args.size() < 2) {
            throw new IllegalArgumentException(args.getFirst() + " needs a file");
        }
        return Path.of(args.get(1));
    }
}
