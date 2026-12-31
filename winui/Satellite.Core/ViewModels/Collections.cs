using System.Collections.ObjectModel;

namespace Satellite.Core.ViewModels;

internal static class Collections
{
    /// <summary>
    /// Makes <paramref name="target"/> match <paramref name="source"/>, keeping the
    /// row objects that are already there. The page then only redraws what
    /// changed, and a row keeps its focus and scroll position between readings.
    /// </summary>
    public static void Sync<TRow, TItem>(
        this ObservableCollection<TRow> target,
        IReadOnlyList<TItem> source,
        Func<TRow, TItem, bool> same,
        Func<TItem, TRow> create,
        Action<TRow, TItem> update)
    {
        for (var i = 0; i < source.Count; i++)
        {
            var at = -1;
            for (var j = i; j < target.Count; j++)
            {
                if (same(target[j], source[i]))
                {
                    at = j;
                    break;
                }
            }
            if (at < 0)
            {
                target.Insert(i, create(source[i]));
            }
            else if (at != i)
            {
                target.Move(at, i);
            }
            update(target[i], source[i]);
        }
        while (target.Count > source.Count)
        {
            target.RemoveAt(target.Count - 1);
        }
    }
}
