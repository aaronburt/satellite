using Microsoft.UI.Dispatching;
using Microsoft.UI.Xaml;

namespace Satellite.Desktop;

public static class Program
{
    [STAThread]
    public static void Main()
    {
        WinRT.ComWrappersSupport.InitializeComWrappers();
        Application.Start(start =>
        {
            // Without this, "await" would not come back to the thread that draws.
            SynchronizationContext.SetSynchronizationContext(
                new DispatcherQueueSynchronizationContext(DispatcherQueue.GetForCurrentThread()));
            _ = new App();
        });
    }
}
