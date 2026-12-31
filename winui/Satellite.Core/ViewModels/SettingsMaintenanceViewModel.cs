using CommunityToolkit.Mvvm.ComponentModel;
using Satellite.Core.Agent;

namespace Satellite.Core.ViewModels;

/// <summary>Settings, Maintenance: updates, export and import.</summary>
public sealed partial class SettingsMaintenanceViewModel : ObservableObject
{
    private readonly AppSession session;

    public ToggleRow CheckUpdates { get; }

    public ToggleRow AutoUpdate { get; }

    [ObservableProperty]
    public partial string ExportPassphrase { get; set; } = "";

    [ObservableProperty]
    public partial string ImportFileName { get; private set; } = "";

    [ObservableProperty]
    public partial string ImportPassphrase { get; set; } = "";

    /// <summary>Keeps two computers from sharing one ID.</summary>
    [ObservableProperty]
    public partial bool UseThisComputersName { get; set; } = true;

    [ObservableProperty]
    public partial bool CanImport { get; private set; }

    [ObservableProperty]
    public partial string ImportResult { get; private set; } = "";

    [ObservableProperty]
    public partial Tone ImportTone { get; private set; }

    private byte[]? importFile;

    public SettingsMaintenanceViewModel(AppSession session)
    {
        this.session = session;
        CheckUpdates = new ToggleRow(session.Config, "check_updates", "Look for updates automatically", "Checks GitHub in the background");
        AutoUpdate = new ToggleRow(session.Config, "auto_update", "Download and open the installer", "Runs when an update is found. You finish the steps.",
            enabledWhen: () => session.Config.GetBool("check_updates"));
        session.Config.Changed += () =>
        {
            CheckUpdates.Refresh();
            AutoUpdate.Refresh();
        };
    }

    /// <summary>The settings as a file, or null if that failed. The person has seen why by then.</summary>
    public async Task<ExportedConfig?> ExportAsync()
    {
        ExportedConfig? file = null;
        // Save waiting switches first, so the file has what the person sees.
        await session.Config.FlushAsync();
        await session.TryAsync(async () => file = await session.Client.ExportConfigAsync(ExportPassphrase), "Could not export the settings.");
        return file;
    }

    public void ExportFinished(string fileName)
    {
        session.Notify(NoticeKind.Success, ExportPassphrase.Length > 0
            ? $"Exported to {fileName}, encrypted with your passphrase."
            : $"Exported to {fileName}. Anyone who opens it can read the passwords inside.");
        ExportPassphrase = "";
    }

    public void ChooseImport(string fileName, byte[] content)
    {
        importFile = content;
        ImportFileName = fileName;
        CanImport = true;
        ImportResult = "";
    }

    public async Task ImportAsync()
    {
        if (importFile is not { } file || !CanImport)
        {
            return;
        }
        CanImport = false;
        ImportTone = Tone.Neutral;
        ImportResult = "Importing";
        try
        {
            // A switch still waiting to be saved would otherwise land on top of the import.
            await session.Config.FlushAsync();
            var reply = await session.Client.ImportConfigAsync(file, ImportPassphrase, UseThisComputersName);
            if (reply.Listen is { Moved: true } listen)
            {
                session.Client.MoveTo(session.Client.Address.MovedTo(listen));
            }
            ImportTone = Tone.Good;
            ImportResult = $"Imported. This computer is {reply.NodeId}."
                + (reply.IsNewerVersion ? $" The file came from a newer version ({reply.SourceAppVersion}), so some settings may be missing." : "");
            ImportPassphrase = "";
            await session.Config.LoadAsync();
        }
        catch (Exception ex) when (ex is AgentException or AgentUnreachableException)
        {
            ImportTone = Tone.Critical;
            ImportResult = Text.Sentence(ex.Message);
        }
        finally
        {
            CanImport = true;
        }
    }
}
