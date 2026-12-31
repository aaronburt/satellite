using CommunityToolkit.WinUI.Controls;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation.Peers;
using Microsoft.UI.Xaml.Automation.Provider;
using Satellite.Core.ViewModels;

namespace Satellite.Desktop.Controls;

/// <summary>A settings card that opens the page named in its Tag.</summary>
public sealed partial class LinkCard : SettingsCard
{
    public LinkCard()
    {
        IsClickEnabled = true;
        Click += (_, _) => Open();
    }

    protected override AutomationPeer OnCreateAutomationPeer() => new Peer(this);

    private void Open() => ((App)Application.Current).ShowWindow(Enum.Parse<AppPage>((string)Tag));

    // The toolkit's card tells screen readers that it can be pressed, but fails when they do.
    private sealed partial class Peer(LinkCard card) : SettingsCardAutomationPeer(card), IInvokeProvider
    {
        // Answer first, because the card goes away when the page opens.
        public void Invoke() => card.DispatcherQueue.TryEnqueue(card.Open);

        protected override object GetPatternCore(PatternInterface patternInterface) =>
            patternInterface == PatternInterface.Invoke ? this : base.GetPatternCore(patternInterface)!;
    }
}
